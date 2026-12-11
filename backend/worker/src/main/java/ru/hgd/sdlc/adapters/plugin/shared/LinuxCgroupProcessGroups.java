package ru.hgd.sdlc.adapters.plugin.shared;

import com.sun.jna.Platform;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class LinuxCgroupProcessGroups implements ManagedProcessController.PlatformProcessGroups {
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);
    private final Path root;
    private final WorkerWorkspaceLease lease;

    private LinuxCgroupProcessGroups(Path root, WorkerWorkspaceLease lease) {
        this.root = root;
        this.lease = lease;
    }

    /** Startup probe uses the same atomic cgroup attachment as a real launch. */
    public static LinuxCgroupProcessGroups open(Path delegated, WorkerWorkspaceLease lease, LaunchTicketStore tickets)
            throws IOException, InterruptedException {
        if (!Platform.isLinux()) {
            throw new IOException("cgroup v2 process groups require Linux");
        }
        if (!lease.isHeld()) {
            throw new IOException("Linux process groups require the exclusive workspace lease");
        }
        Path delegation = delegated.toRealPath();
        if (!"cgroup2".equals(Files.getFileStore(delegation).type())
                || !Files.isRegularFile(delegation.resolve("cgroup.controllers"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Configured process directory is not a cgroup v2 hierarchy");
        }
        if (!Files.isWritable(delegation)) {
            throw new IOException("Delegated cgroup v2 directory is read-only for the worker UID: " + delegation);
        }

        Path root = delegation.resolve(tickets.linuxGroupName());
        tickets.verifyLinuxRoot(root);
        try {
            Files.createDirectory(root);
        } catch (FileAlreadyExistsException present) {
            requireDirectory(root);
        }
        var groups = new LinuxCgroupProcessGroups(root, lease);
        groups.probeNativeSpawn(lease.launchDirectory().getParent());
        tickets.bindLinuxRoot(root);
        return groups;
    }

    @Override
    public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws IOException {
        requireWorkspace();
        Path group = group(ticket);
        prepareGroup(group);
        return PosixChildProcess.spawn(request, ticket.launchId(), group);
    }

    @Override
    public ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) throws IOException, InterruptedException {
        requireWorkspace();
        return stopGroup(group(ticket), timeout);
    }

    private Path group(LaunchTicket ticket) {
        return root.resolve(ticket.incarnationId() + "-" + ticket.runId() + "-" + ticket.launchId());
    }

    private void probeNativeSpawn(Path workingDirectory) throws IOException, InterruptedException {
        var probeId = UUID.randomUUID();
        Path group = root.resolve("probe-" + probeId);
        prepareGroup(group);
        try {
            var request = new ProcessExecutionRequest(null, List.of("/bin/true"), workingDirectory,
                    (int) PROBE_TIMEOUT.toSeconds(), null, null, false);
            var process = PosixChildProcess.spawn(request, probeId, group);
            try (var stdin = process.getOutputStream(); var stdout = process.getInputStream();
                 var stderr = process.getErrorStream()) {
                if (!process.waitFor(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS) || process.exitValue() != 0) {
                    throw new IOException("Probe process did not exit successfully");
                }
            }
        } catch (IOException | InterruptedException failure) {
            try {
                var evidence = stopGroup(group, PROBE_TIMEOUT);
                if (!evidence.groupExited()) {
                    failure.addSuppressed(new IOException(evidence.diagnostic()));
                }
            } catch (IOException | InterruptedException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            if (failure instanceof InterruptedException) {
                throw failure;
            }
            throw new IOException("Atomic cgroup spawn probe failed; glibc 2.39+ and clone3 with CLONE_INTO_CGROUP are required",
                    failure);
        }
        var evidence = stopGroup(group, PROBE_TIMEOUT);
        if (!evidence.groupExited()) {
            throw new IOException(evidence.diagnostic());
        }
    }

    private void prepareGroup(Path group) throws IOException {
        requireDirectory(root);
        Files.createDirectory(group);
        if (!Files.isWritable(group.resolve("cgroup.kill"))) {
            Files.delete(group);
            throw new IOException("cgroup.kill is not writable for the worker UID");
        }
    }

    private ExitEvidence stopGroup(Path group, Duration timeout) throws IOException, InterruptedException {
        requireDirectory(root);
        try {
            requireDirectory(group);
        } catch (NoSuchFileException noGroup) {
            // The bound parent is still present. No child was started here or the group was already reaped.
            return new ExitEvidence(true, "");
        }

        long started = System.nanoTime();
        long budget = timeout.toNanos();
        if (!groupEmpty(group)) {
            sendTerm(group);
            if (!awaitEmpty(group, started, Math.min(TimeUnit.SECONDS.toNanos(1), budget / 2))) {
                Files.writeString(group.resolve("cgroup.kill"), "1", StandardOpenOption.WRITE);
                if (!awaitEmpty(group, started, budget)) {
                    return new ExitEvidence(false, "Linux cgroup is still populated");
                }
            }
        }
        for (Path child : directories(group).stream().sorted(Comparator.reverseOrder()).toList()) {
            Files.delete(child);
        }
        return new ExitEvidence(true, "");
    }

    private void sendTerm(Path group) throws IOException {
        for (Path directory : directories(group)) {
            Path processes = directory.resolve("cgroup.procs");
            for (String line : Files.readAllLines(processes)) {
                if (line.isBlank()) {
                    continue;
                }
                var member = ProcessHandle.of(Long.parseLong(line));
                if (member.isPresent() && Files.readAllLines(processes).contains(line)) {
                    // ProcessHandle also guards the birth time against a recycled PID.
                    member.get().destroy();
                }
            }
        }
    }

    private List<Path> directories(Path root) throws IOException {
        try (var tree = Files.walk(root)) {
            return tree.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList();
        }
    }

    private boolean awaitEmpty(Path group, long started, long budget) throws IOException, InterruptedException {
        while (!groupEmpty(group)) {
            long remaining = budget - (System.nanoTime() - started);
            if (remaining <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(25)));
        }
        return true;
    }

    private boolean groupEmpty(Path group) throws IOException {
        return emptyEvent(Files.readAllLines(group.resolve("cgroup.events")));
    }

    static boolean emptyEvent(List<String> events) throws IOException {
        Boolean empty = null;
        for (String line : events) {
            String[] fields = line.strip().split("\\s+");
            if (!fields[0].equals("populated")) {
                continue;
            }
            if (empty != null || fields.length != 2 || !("0".equals(fields[1]) || "1".equals(fields[1]))) {
                throw new IOException("Invalid populated field in cgroup.events");
            }
            empty = fields[1].equals("0");
        }
        if (empty == null) {
            throw new IOException("Missing populated field in cgroup.events");
        }
        return empty;
    }

    private static void requireDirectory(Path path) throws IOException {
        if (!Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory()) {
            throw new IOException("Managed cgroup path is not a directory");
        }
    }

    private void requireWorkspace() throws IOException {
        if (!lease.isHeld()) {
            throw new IOException("Worker no longer holds the workspace lease for its cgroups");
        }
    }
}
