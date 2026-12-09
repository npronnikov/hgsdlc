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
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;

import java.io.IOException;
import java.nio.file.Path;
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
            ObjectMapper mapper, Environment environment) throws IOException, InterruptedException {
        var identity = new Identity(workerId, UUID.randomUUID());
        var root = Path.of(workspaceRoot).toRealPath();
        var lease = WorkerWorkspaceLease.acquire(root, volumeId, identity.workerId());
        try {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, identity.workerId(), mapper);
            var platform = openPlatform(ApplicationRole.read(environment), delegatedCgroup, lease, tickets);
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
            WorkerWorkspaceLease lease, LaunchTicketStore tickets) throws IOException, InterruptedException {
        if (role == ApplicationRole.STANDALONE && Platform.isMac()) {
            return new MacOsProcessGroups(tickets);
        }
        if (!Platform.isLinux() || delegatedCgroup.isBlank()) {
            throw new IllegalStateException("Owned runtime requires Linux with hgsdlc.worker.process-cgroup or standalone macOS");
        }
        return LinuxCgroupProcessGroups.open(Path.of(delegatedCgroup), lease, tickets);
    }

    record WorkerProcessResources(Path root, WorkerWorkspaceLease lease, WorkerRunProcesses processes) {}
}
