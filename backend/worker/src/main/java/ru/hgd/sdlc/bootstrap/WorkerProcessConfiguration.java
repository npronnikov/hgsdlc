package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.jna.Platform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.agent.profile.GatewayModelClient;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxCgroupProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.PreviousWriterFence;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerGitSsh;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRecycle;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
public class WorkerProcessConfiguration {
    private static final Set<WorkerWorkspaceLease> JVM_LEASES = ConcurrentHashMap.newKeySet();

    @Bean
    AgentProfile agentProfile(Environment environment) {
        var role = ApplicationRole.read(environment);
        String mode = environment.getProperty("HGSDLC_AGENT_AUTH_MODE",
                role == ApplicationRole.WORKER ? "profile" : "local");
        String file = environment.getProperty("HGSDLC_AGENT_PROFILE_FILE");
        return AgentProfileLoader.load(file, mode, role == ApplicationRole.WORKER);
    }

    @Bean
    GatewayModelClient gatewayModelClient() {
        return new GatewayModelClient();
    }

    @Bean
    @DependsOnDatabaseInitialization
    WorkerProcessResources workerProcessResources(
            @Value("${hgsdlc.worker.id:}") String configuredWorkerId,
            @Value("${hgsdlc.worker.workspace-root:}") String configuredWorkspaceRoot,
            @Value("${hgsdlc.worker.workspace-volume-id:}") UUID configuredVolumeId,
            @Value("${hgsdlc.worker.process-cgroup:}") String delegatedCgroup,
            @Value("${hgsdlc.process-supervisor.path:}") String supervisorPath,
            @Value("${hgsdlc.process-supervisor.control-root:}") String controlRoot,
            @Value("${hgsdlc.worker.operator-recovery-enabled:false}") boolean operatorRecoveryEnabled,
            ObjectMapper mapper, Environment environment, WorkerRegistryRepository registry) throws IOException, InterruptedException {
        var role = ApplicationRole.read(environment);
        boolean landlock = requireLandlock(environment.getProperty("hgsdlc.worker.agent-sandbox", "off"),
                role, Platform.isLinux(), delegatedCgroup);
        if (landlock) {
            verifyDependencies(Path.of("/var/cache/hgsdlc/dependencies"));
        }
        String workerId = configuredWorkerId;
        if (workerId.isBlank()) {
            if (role != ApplicationRole.STANDALONE) {
                throw new IllegalStateException("Set hgsdlc.worker.id for the worker role");
            }
            workerId = environment.getRequiredProperty("hgsdlc.worker.standalone-id");
        }
        if (WorkerRegistryRepository.LEGACY_HISTORY_OWNER.equals(workerId)) {
            throw new IllegalArgumentException("The configured worker ID is reserved for records migrated from Worker v1");
        }
        String workspaceRoot = role == ApplicationRole.STANDALONE && configuredWorkspaceRoot.isBlank()
                ? environment.getRequiredProperty("hgsdlc.worker.standalone-workspace-root") : configuredWorkspaceRoot;
        if (workspaceRoot.isBlank()) {
            throw new IllegalStateException("Set hgsdlc.worker.workspace-root");
        }
        var mount = Path.of(workspaceRoot);
        UUID volumeId = configuredVolumeId;
        if (volumeId == null) {
            if (role != ApplicationRole.STANDALONE) {
                throw new IllegalStateException("Set hgsdlc.worker.workspace-volume-id for the worker role");
            }
            volumeId = WorkerWorkspaceLease.standaloneVolumeId(mount, registry.findByWorkerId(workerId).isEmpty());
        }
        var identity = new Identity(workerId, UUID.randomUUID());
        var root = mount.toRealPath();
        var gitSsh = WorkerGitSsh.load(environment.getProperty(WorkerGitSsh.ENV, ""), landlock, root);
        var lease = WorkerWorkspaceLease.acquire(root, volumeId, identity.workerId());
        try {
            var incumbent = registry.findByWorkerId(workerId).orElse(null);
            UUID expectedBinding = incumbent == null ? null : incumbent.registration().workspaceBindingId();
            lease.bindWorkspace(expectedBinding, incumbent != null);
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, identity.workerId(), mapper);
            var recycle = Platform.isLinux() && delegatedCgroup.isBlank() ? new WorkerRecycle() : null;
            var generationDirectory = lease.launchDirectory().resolveSibling("generations");
            var fence = recycle != null || !Files.notExists(generationDirectory, NOFOLLOW_LINKS)
                    ? new PreviousWriterFence(generationDirectory, volumeId, workerId, mapper)
                    : null;
            if (recycle == null && fence != null && !fence.unresolvedGenerations().isEmpty()) {
                throw new IllegalStateException("Process adapter cannot bypass an unresolved supervisor generation");
            }
            var platform = openPlatform(role, delegatedCgroup, supervisorPath,
                    controlRoot, root, lease, tickets, mapper, recycle, landlock, gitSsh);
            var processes = new WorkerRunProcesses(lease, volumeId, identity,
                    new ManagedProcessController(tickets, platform), recycle == null ? null : fence, recycle,
                    operatorRecoveryEnabled ? registry : null, landlock, gitSsh);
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
    WorkerRegistrationSession workerRegistrationSession(WorkerProcessResources resources,
            @Value("${hgsdlc.worker.endpoint:}") URI configuredEndpoint,
            @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile,
            WorkerRegistryRepository registry, Environment environment) {
        URI endpoint = configuredEndpoint;
        if (endpoint == null || endpoint.toString().isEmpty()) {
            if (ApplicationRole.read(environment) != ApplicationRole.STANDALONE) {
                throw new IllegalStateException("Set hgsdlc.worker.endpoint for the worker role");
            }
            endpoint = environment.getRequiredProperty("hgsdlc.worker.standalone-endpoint", URI.class);
        }
        return new WorkerRegistrationSession(resources.processes().identity(), endpoint, resources.root().toString(),
                executionProfile, registry, () -> 0,
                () -> resources.lease().verifyMountedVolume() && !resources.processes().isQuarantined(),
                resources.processes()::previousWritersGone, resources.lease().workspaceBindingId());
    }

    @Bean
    WorkerRunProcesses workerRunProcesses(WorkerProcessResources resources) {
        return resources.processes();
    }

    @Bean
    RunActivityRegistry workerRunActivities(WorkerRunProcesses processes) {
        return processes.activities();
    }

    static void verifyDependencies(Path cache) throws IOException {
        if (!Files.isDirectory(cache, NOFOLLOW_LINKS) || !cache.equals(cache.toRealPath())
                || !Files.isReadable(cache) || !Files.getFileStore(cache).isReadOnly()) {
            throw new IOException("Landlock requires the read-only dependency mount");
        }
    }

    static boolean requireLandlock(String mode, ApplicationRole role, boolean linux, String delegatedCgroup) {
        boolean landlock = switch (mode) {
            case "off" -> false;
            case "landlock" -> true;
            default -> throw new IllegalStateException("Unknown hgsdlc.worker.agent-sandbox");
        };
        if (landlock && (role != ApplicationRole.WORKER || !linux || !delegatedCgroup.isBlank())) {
            throw new IllegalStateException("Landlock requires a Linux worker with the native supervisor");
        }
        return landlock;
    }

    private ManagedProcessController.PlatformProcessGroups openPlatform(ApplicationRole role, String delegatedCgroup,
            String supervisorPath, String controlRoot, Path workspace, WorkerWorkspaceLease lease, LaunchTicketStore tickets,
            ObjectMapper mapper, WorkerRecycle recycle, boolean landlock, WorkerGitSsh gitSsh) throws IOException, InterruptedException {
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
        return LinuxSubreaperProcessLauncher.open(executable, directory, tickets, mapper, recycle::quarantine, landlock, gitSsh);
    }

    record WorkerProcessResources(Path root, WorkerWorkspaceLease lease, WorkerRunProcesses processes) {}
}
