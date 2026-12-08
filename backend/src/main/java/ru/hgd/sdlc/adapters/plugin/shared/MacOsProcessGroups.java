package ru.hgd.sdlc.adapters.plugin.shared;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.NativeLongByReference;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public final class MacOsProcessGroups implements ManagedProcessController.PlatformProcessGroups {
    private static final int BSD_INFO = 3;
    private static final int BSD_STATUS_OFFSET = 4;
    private static final int BSD_EFFECTIVE_UID_OFFSET = 20;
    private static final int ZOMBIE = 5;
    private static final int CTL_KERN = 1;
    private static final int KERN_PROCARGS2 = 49;
    private static final int PROC_ARGS_LIMIT = 2 * 1024 * 1024;
    private static final Darwin OS = Native.load(Platform.C_LIBRARY_NAME, Darwin.class);

    private final LaunchTicketStore tickets;

    public MacOsProcessGroups(LaunchTicketStore tickets) {
        if (!Platform.isMac()) {
            throw new IllegalStateException("Darwin process groups require macOS");
        }
        this.tickets = tickets;
    }

    @Override
    public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws IOException {
        var process = PosixChildProcess.spawn(request, ticket.launchId(), null);
        int pid = Math.toIntExact(process.pid());
        try {
            var birth = process.info().startInstant()
                    .orElseThrow(() -> new IOException("Cannot read the birth time of the suspended child"));
            int group = PosixChildProcess.processGroup(pid);
            if (group != pid) {
                throw new IOException("The suspended child did not enter its own process group");
            }
            tickets.recordProcessIdentity(ticket, new PosixProcessIdentity(pid, group, birth));
            process.resumeSuspended();
            return process;
        } catch (IOException | RuntimeException failure) {
            process.destroyForcibly();
            try {
                process.getOutputStream().close();
                process.getInputStream().close();
                process.getErrorStream().close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @Override
    public ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) throws IOException, InterruptedException {
        var identity = tickets.readProcessIdentity(ticket).orElse(null);
        int group = identity == null ? findSuspendedGroup(ticket) : identity.groupId();
        if (group == 0) {
            return new ExitEvidence(true, "");
        }

        long started = System.nanoTime();
        long budget = timeout.toNanos();
        long grace = Math.min(TimeUnit.SECONDS.toNanos(1), budget / 2);
        var identified = new HashSet<ProcessHandle>();
        var previouslySignaled = new HashSet<ProcessHandle>();
        while (true) {
            var members = members(group);
            if (members.isEmpty()) {
                return new ExitEvidence(true, "");
            }
            Set<ProcessHandle> anchors = new HashSet<>();
            for (var member : members) {
                if (containsMarker(Math.toIntExact(member.pid()), PosixChildProcess.ANCHOR_ARG + ticket.launchId())) {
                    anchors.add(member);
                }
            }
            if (anchors.isEmpty() && !verifiedGroup(ticket, identity, members, identified)) {
                return new ExitEvidence(false, "Cannot verify ownership of the live macOS process group");
            }
            identified.addAll(members);
            long elapsed = System.nanoTime() - started;
            if (elapsed >= budget) {
                return new ExitEvidence(false, "macOS process group has live members");
            }
            // Keep the group marker alive while its writers terminate. Signal the anchor once it is alone.
            boolean onlyAnchors = anchors.size() == members.size();
            boolean force = elapsed >= grace;
            for (var member : members) {
                if ((onlyAnchors || !anchors.contains(member)) && (force || previouslySignaled.add(member))) {
                    signalMember(member, group, force);
                }
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(budget - elapsed, TimeUnit.MILLISECONDS.toNanos(25)));
        }
    }

    private boolean verifiedGroup(LaunchTicket ticket, PosixProcessIdentity identity, List<ProcessHandle> members,
            Set<ProcessHandle> identified) {
        return members.stream().anyMatch(member -> identified.contains(member)
                || (identity != null && member.pid() == identity.pid()
                        && member.info().startInstant().filter(identity.birth()::equals).isPresent())
                || hasLaunchMarker(Math.toIntExact(member.pid()), ticket));
    }

    private void signalMember(ProcessHandle member, int group, boolean force) {
        // ProcessHandle verifies the birth time at signal delivery. Membership is checked again by the caller.
        if (PosixChildProcess.processGroup(Math.toIntExact(member.pid())) == group) {
            if (force) {
                member.destroyForcibly();
            } else {
                member.destroy();
            }
        }
    }

    private int findSuspendedGroup(LaunchTicket ticket) throws IOException {
        Set<Integer> groups = new HashSet<>();
        int uid = OS.geteuid();
        try (var processes = ProcessHandle.allProcesses()) {
            processes.forEach(process -> {
                int pid = Math.toIntExact(process.pid());
                if (processInfo(pid, BSD_EFFECTIVE_UID_OFFSET).filter(value -> value == uid).isPresent()
                        && hasLaunchMarker(pid, ticket)) {
                    int group = PosixChildProcess.processGroup(pid);
                    if (group > 1) {
                        groups.add(group);
                    }
                }
            });
        }
        if (groups.size() > 1) {
            throw new IOException("The same launch marker appears in multiple macOS process groups");
        }
        return groups.stream().findFirst().orElse(0);
    }

    private List<ProcessHandle> members(int group) {
        try (var processes = ProcessHandle.allProcesses()) {
            return processes.filter(process -> {
                int pid = Math.toIntExact(process.pid());
                return PosixChildProcess.processGroup(pid) == group
                        && processInfo(pid, BSD_STATUS_OFFSET).orElse(0) != ZOMBIE;
            }).toList();
        }
    }

    private Optional<Integer> processInfo(int pid, int offset) {
        try (var info = new Memory(256)) {
            int read = OS.proc_pidinfo(pid, BSD_INFO, 0, info, (int) info.size());
            return read >= offset + Integer.BYTES ? Optional.of(info.getInt(offset)) : Optional.empty();
        }
    }

    private boolean hasLaunchMarker(int pid, LaunchTicket ticket) {
        return containsMarker(pid, PosixChildProcess.LAUNCH_ARG + ticket.launchId(),
                PosixChildProcess.LAUNCH_ENV + "=" + ticket.launchId());
    }

    private boolean containsMarker(int pid, String... markers) {
        int[] path = {CTL_KERN, KERN_PROCARGS2, pid};
        var size = new NativeLongByReference();
        if (OS.sysctl(path, path.length, null, size, null, new NativeLong(0)) != 0
                || size.getValue().longValue() <= Integer.BYTES || size.getValue().longValue() > PROC_ARGS_LIMIT) {
            return false;
        }
        try (var data = new Memory(size.getValue().longValue())) {
            if (OS.sysctl(path, path.length, data, size, null, new NativeLong(0)) != 0) {
                return false;
            }
            byte[] raw = data.getByteArray(0, size.getValue().intValue());
            byte[][] expected = Arrays.stream(markers).map(marker -> marker.getBytes(StandardCharsets.US_ASCII))
                    .toArray(byte[][]::new);
            int start = Integer.BYTES; // procargs2 also returns argc before its NUL-delimited values.
            for (int end = start; end < raw.length; end++) {
                if (raw[end] == 0) {
                    for (var marker : expected) {
                        if (Arrays.equals(raw, start, end, marker, 0, marker.length)) {
                            return true;
                        }
                    }
                    start = end + 1;
                }
            }
            return false;
        }
    }

    private interface Darwin extends Library {
        int geteuid();
        int proc_pidinfo(int pid, int flavor, long arg, Pointer data, int length);
        int sysctl(int[] path, int pathLength, Pointer destination, NativeLongByReference size,
                Pointer update, NativeLong updateLength);
    }
}
