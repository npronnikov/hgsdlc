package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class AcpProcessGroups {
    private static final String IDENTITY = "identity.json";
    private final Path registryRoot;
    private final Path generation;
    private final Path cgroupRoot;
    private final Duration terminationGrace;
    private final ObjectMapper json;
    private final WorkerTestControls controls;

    public AcpProcessGroups(WorkerRegistryService registry, ObjectMapper json, WorkerTestControls controls,
                            @Value("${lab.worker.workspace}") Path workspace,
                            @Value("${LAB_ACP_CGROUP_ROOT:}") String delegatedCgroup,
                            @Value("${hgsdlc.acp.termination-grace:2s}") Duration terminationGrace) throws IOException {
        if (Platform.isWindows()) {
            throw new IOException("ACP requires WSL2 on Windows. Start the JVM inside a WSL2 distribution.");
        }
        this.json = json;
        this.controls = controls;
        this.terminationGrace = terminationGrace;
        var ownedWorkspace = workspace.toRealPath();
        this.registryRoot = ownedWorkspace.resolve(".acp-groups");
        this.generation = Files.createDirectories(registryRoot.resolve(registry.incarnation().toString()));
        if (Platform.isLinux()) {
            cgroupRoot = configureCgroups(delegatedCgroup, ownedWorkspace);
        } else if (Platform.isMac()) {
            cgroupRoot = null;
        } else {
            throw new IOException("Native ACP groups require Linux or macOS");
        }
    }

    private Path configureCgroups(String delegatedCgroup, Path workspace) throws IOException {
        if (delegatedCgroup.isBlank()) throw new IOException("Set LAB_ACP_CGROUP_ROOT to a delegated cgroup v2 directory");
        try {
            NativeLibrary.getInstance(Platform.C_LIBRARY_NAME).getFunction("posix_spawnattr_setcgroup_np");
        } catch (UnsatisfiedLinkError unavailable) {
            throw new IOException("Linux ACP requires glibc 2.39 or newer", unavailable);
        }
        var delegation = Path.of(delegatedCgroup).toRealPath();
        if (!Files.isRegularFile(delegation.resolve("cgroup.controllers"))) {
            throw new IOException("LAB_ACP_CGROUP_ROOT must refer to a cgroup v2 directory");
        }
        var root = delegation.resolve("hgsdlc-" + ChecksumUtil.sha256(workspace.toString()));
        var binding = registryRoot.resolve("cgroup-root");
        if (Files.exists(binding) && !Files.readString(binding).equals(root.toString())) {
            throw new IOException("The delegated ACP cgroup root changed for this workspace");
        }
        Files.createDirectories(root.resolve(generation.getFileName()));
        if (!Files.isWritable(root.resolve("cgroup.kill"))) {
            throw new IOException("ACP requires a delegated cgroup v2 subtree with writable cgroup.kill");
        }
        if (!Files.exists(binding)) writeAtomically(binding, root.toString());
        return root;
    }

    public Launch reserve(UUID contextId, boolean runScoped) {
        return new Launch(contextId, generation.resolve(contextId + "_" + UUID.randomUUID()), runScoped);
    }

    public Process spawn(Launch launch, ProcessBuilder builder) throws IOException {
        synchronized (launch) {
            requireActive(launch);
            Files.createDirectory(launch.directory);
            Path cgroup = cgroup(launch.directory);
            if (cgroup != null) Files.createDirectory(cgroup);
            return NativeAcpProcess.spawn(builder, launch.id(), cgroup);
        }
    }

    public void prepareToInitialize(Launch launch, Process process) throws IOException {
        if (launch.runScoped) controls.hit(WorkerTestControls.Point.AFTER_ACP_SPAWN, launch.contextId);
        synchronized (launch) {
            requireActive(launch);
            if (NativeAcpProcess.MAC) {
                Instant birth = process.info().startInstant()
                        .orElseThrow(() -> new IOException("Cannot identify the suspended ACP process"));
                writeAtomically(launch.directory.resolve(IDENTITY), json.writeValueAsString(Map.of(
                        "pgid", process.pid(), "born", birth.toString())));
                NativeAcpProcess.resume(Math.toIntExact(process.pid()));
            }
        }
    }

    private void requireActive(Launch launch) {
        if (launch.revoked) throw new AcpRuntimeException("RUN_CANCELLED", "ACP launch was revoked");
    }

    public void stop(Launch launch) {
        synchronized (launch) {
            launch.revoked = true;
            try {
                stopDirectory(launch.directory);
            } catch (IOException failure) {
                throw unconfirmed(failure.getMessage());
            }
        }
    }

    /** Called with the worker's workspace lease held and before advertising readiness. */
    void reconcilePreviousGenerations() {
        try (var generations = Files.list(registryRoot)) {
            for (Path former : generations.filter(path -> !path.equals(generation))
                    .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                try (var launches = Files.list(former)) {
                    for (Path ticket : launches.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                        stopDirectory(ticket);
                    }
                }
                Path formerCgroup = cgroup(former);
                if (formerCgroup != null) Files.deleteIfExists(formerCgroup);
                Files.deleteIfExists(former.resolve("acp-group.py"));
                Files.delete(former);
            }
        } catch (IOException failure) {
            throw unconfirmed(failure.getMessage());
        }
    }

    /** Only after the local task has exited: a PID-less command may still own a durable ticket. */
    void stopRun(UUID runId) {
        try (var launches = Files.list(generation)) {
            for (Path ticket : launches.filter(path -> path.getFileName().toString().startsWith(runId + "_"))
                    .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                stopDirectory(ticket);
            }
        } catch (IOException failure) {
            throw unconfirmed(failure.getMessage());
        }
    }

    private void stopDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        Path cgroup = cgroup(directory);
        if (cgroup != null && Files.isDirectory(cgroup)) {
            stopCgroup(cgroup);
        } else if (NativeAcpProcess.MAC || Files.isRegularFile(directory.resolve("lock"))) {
            // Older JARs may have a wrapper waiting to enter its launch lock.
            int legacyLock = Files.isRegularFile(directory.resolve("lock"))
                    ? NativeAcpProcess.open(directory.resolve("lock")) : -1;
            try {
                if (legacyLock >= 0) NativeAcpProcess.lockExclusive(legacyLock);
                Files.deleteIfExists(directory.resolve("permit"));
                stopPosixGroups(directory);
            } finally {
                NativeAcpProcess.close(legacyLock);
            }
        }
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) Files.delete(file);
        }
        Files.delete(directory);
    }

    private Path cgroup(Path local) { return cgroupRoot == null ? null : cgroupRoot.resolve(registryRoot.relativize(local)); }

    private void stopCgroup(Path group) throws IOException {
        if (!empty(group)) {
            try (var groups = Files.walk(group)) {
                for (Path memberGroup : groups.filter(Files::isDirectory).toList()) {
                    var processes = memberGroup.resolve("cgroup.procs");
                    for (String id : Files.readAllLines(processes)) {
                        if (!id.isBlank()) {
                            var process = ProcessHandle.of(Long.parseLong(id)).orElse(null);
                            if (process != null && Files.readAllLines(processes).contains(id)) process.destroy();
                        }
                    }
                }
            }
            if (!awaitEmpty(() -> empty(group))) {
                Files.writeString(group.resolve("cgroup.kill"), "1");
                if (!awaitEmpty(() -> empty(group))) throw new IOException("ACP cgroup is still populated: " + group);
            }
        }
        try (var groups = Files.walk(group)) {
            for (Path child : groups.filter(Files::isDirectory).sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(child);
            }
        }
    }

    private boolean empty(Path cgroup) throws IOException {
        return Files.readAllLines(cgroup.resolve("cgroup.events")).contains("populated 0");
    }

    private void stopPosixGroups(Path ticket) throws IOException {
        String launchId = ticket.getFileName().toString();
        var saved = ticket.resolve(IDENTITY);
        Identity identity = Files.isRegularFile(saved) ? readIdentity(saved) : null;
        var groups = new java.util.HashSet<Integer>();
        if (identity != null) groups.add(identity.pgid());
        try (var processes = ProcessHandle.allProcesses()) {
            processes.filter(NativeAcpProcess::live).filter(process -> matches(process, launchId))
                    .map(process -> NativeAcpProcess.group(Math.toIntExact(process.pid())))
                    .filter(group -> group > 1).forEach(groups::add);
        }
        for (int group : groups) {
            if (!ownsGroup(group, launchId, identity)) continue;
            NativeAcpProcess.signal(-group, NativeAcpProcess.TERM);
            if (!awaitEmpty(() -> members(group).isEmpty())) {
                if (ownsGroup(group, launchId, identity)) NativeAcpProcess.signal(-group, NativeAcpProcess.KILL);
                if (!awaitEmpty(() -> members(group).isEmpty())) throw new IOException("ACP process group is still alive: " + group);
            }
        }
    }

    private Identity readIdentity(Path file) throws IOException {
        var identity = json.readTree(file.toFile());
        int group = identity.path("pgid").asInt();
        if (group <= 1) throw new IOException("Invalid ACP process group in " + file);
        var birth = identity.path("born");
        return new Identity(group, birth.isTextual() ? Instant.parse(birth.asText()) : null);
    }

    private boolean ownsGroup(int group, String launchId, Identity identity) throws IOException {
        var members = members(group);
        if (members.isEmpty()) return false;
        if (identity != null && identity.pgid() == group && identity.born() != null
                && members.stream().anyMatch(process -> process.pid() == group
                    && process.info().startInstant().filter(identity.born()::equals).isPresent())) return true;
        if (members.stream().anyMatch(process -> matches(process, launchId))) return true;
        throw new IOException("Cannot verify ownership of ACP process group " + group + " for " + launchId);
    }

    private List<ProcessHandle> members(int group) {
        try (var processes = ProcessHandle.allProcesses()) {
            return processes.filter(process -> NativeAcpProcess.group(Math.toIntExact(process.pid())) == group)
                    .filter(NativeAcpProcess::live).toList();
        }
    }

    private boolean matches(ProcessHandle process, String launchId) {
        int pid = Math.toIntExact(process.pid());
        if (NativeAcpProcess.MAC) return NativeAcpProcess.matchesDarwinLaunch(pid, launchId);
        try {
            String environment = Files.readString(Path.of("/proc", Integer.toString(pid), "environ"), StandardCharsets.ISO_8859_1);
            return java.util.Arrays.asList(environment.split("\\x00")).contains("HGSDLC_LAB_ACP_LAUNCH_ID=" + launchId);
        } catch (IOException unavailable) {
            return false;
        }
    }

    private boolean awaitEmpty(EmptyCheck check) throws IOException {
        long deadline = System.nanoTime() + terminationGrace.toNanos();
        boolean interrupted = Thread.interrupted();
        try {
            while (!check.isEmpty()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                try {
                    TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
                } catch (InterruptedException stopped) {
                    interrupted = true;
                }
            }
            return true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void writeAtomically(Path file, String value) throws IOException {
        var temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, value);
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
    }

    private AcpRuntimeException unconfirmed(String reason) {
        return new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", reason);
    }

    private record Identity(int pgid, Instant born) {}

    @FunctionalInterface
    private interface EmptyCheck { boolean isEmpty() throws IOException; }

    public static final class Launch {
        private final UUID contextId;
        private final Path directory;
        private final boolean runScoped;
        private boolean revoked;

        private Launch(UUID contextId, Path directory, boolean runScoped) {
            this.contextId = contextId;
            this.directory = directory;
            this.runScoped = runScoped;
        }

        private String id() { return directory.getFileName().toString(); }
    }
}
