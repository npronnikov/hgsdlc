package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.jna.Platform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxCgroupProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerRuntimeConfiguration.RuntimeRole.class)
class WorkerProcessConfiguration {
    private static final Set<WorkerWorkspaceLease> JVM_LEASES = ConcurrentHashMap.newKeySet();

    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.enabled", havingValue = "true")
    WorkerProcessResources workerProcessResources(
            @Value("${hgsdlc.worker.id}") String workerId,
            @Value("${hgsdlc.worker.workspace-root}") String workspaceRoot,
            @Value("${hgsdlc.worker.workspace-volume-id}") UUID volumeId,
            @Value("${hgsdlc.worker.process-cgroup:}") String delegatedCgroup,
            @Value("${hgsdlc.process-supervisor.path:}") String supervisorPath,
            @Value("${hgsdlc.process-supervisor.control-root:}") String controlRoot,
            ObjectMapper mapper, Environment environment) throws IOException, InterruptedException {
        var identity = new Identity(workerId, UUID.randomUUID());
        var root = Path.of(workspaceRoot).toRealPath();
        var lease = WorkerWorkspaceLease.acquire(root, volumeId, identity.workerId());
        try {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, identity.workerId(), mapper);
            var platform = openPlatform(ApplicationRole.read(environment), delegatedCgroup, supervisorPath,
                    controlRoot, root, lease, tickets, mapper);
            var processes = new WorkerRunProcesses(lease, volumeId, identity,
                    new ManagedProcessController(tickets, platform));
            // Keep the channel reachable through JVM termination, even if Spring has
            // already destroyed the beans while native or Java cleanup is still running.
            JVM_LEASES.add(lease);
            return new WorkerProcessResources(root, lease, processes);
        } catch (IOException | InterruptedException | RuntimeException | Error failure) {
            try {
                lease.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.enabled", havingValue = "true")
    WorkerRunProcesses workerRunProcesses(WorkerProcessResources resources) {
        return resources.processes();
    }

    @Bean
    @ConditionalOnProperty(name = "hgsdlc.worker.enabled", havingValue = "true")
    RunActivityRegistry workerRunActivities(WorkerRunProcesses processes) {
        return processes.activities();
    }

    private ManagedProcessController.PlatformProcessGroups openPlatform(ApplicationRole role, String delegatedCgroup,
            String supervisorPath, String controlRoot, Path workspace, WorkerWorkspaceLease lease, LaunchTicketStore tickets,
            ObjectMapper mapper) throws IOException, InterruptedException {
        if (role == ApplicationRole.STANDALONE && Platform.isMac()) {
            return new MacOsProcessGroups(tickets);
        }
        if (!Platform.isLinux()) {
            throw new IllegalStateException("Owned runtime requires Linux or standalone macOS");
        }
        if (!delegatedCgroup.isBlank()) {
            if (!supervisorPath.isBlank()) {
                throw new IllegalStateException("Configure either a process supervisor or a delegated cgroup");
            }
            return LinuxCgroupProcessGroups.open(Path.of(delegatedCgroup), lease, tickets);
        }
        var executable = Path.of(supervisorPath.isBlank() ? "/usr/local/bin/hgsdlc-process-supervisor" : supervisorPath);
        Path directory;
        if (controlRoot.isBlank()) {
            directory = Files.createTempDirectory("hgsdlc-ctl-");
            directory.toFile().deleteOnExit();
        } else {
            directory = Path.of(controlRoot).toAbsolutePath().normalize();
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
        }
        if (directory.toRealPath().startsWith(workspace)) {
            throw new IllegalStateException("Supervisor control sockets require a directory outside the worker workspace");
        }
        return LinuxSubreaperProcessLauncher.open(executable, directory, tickets, mapper);
    }

    record WorkerProcessResources(Path root, WorkerWorkspaceLease lease, WorkerRunProcesses processes) {}
}
