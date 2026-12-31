package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfile;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpProtocolConfiguration;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunAccess;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunOwnerDataController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceWriteController;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({
        RuntimeCompositionConfiguration.class, WorkerRunWorkspaceConfiguration.class, WorkerHttpProtocolConfiguration.class,
        WorkerRunAccess.class, WorkerRunWorkspaceReadController.class, WorkerRunWorkspaceWriteController.class,
        WorkerRunOwnerDataController.class,
        ProcessExecutionConfiguration.class, WorkspaceFs.class, RunWorkspacePaths.class, RunGitReviewCore.class,
        GitOperationProperties.class, ProjectWorkspacePathResolver.class, ProducedArtifactPaths.class,
        RunRepositoryWorkspaceService.class
})
class WorkspaceWorkerProcess {
    public static void main(String[] args) throws IOException {
        var loader = WorkspaceWorkerProcess.class.getClassLoader();
        if (loader.getResource("ru/hgd/sdlc/bootstrap/HgdSdlcApplication.class") != null
                || loader.getResource("ru/hgd/sdlc/adapters/internal/worker/WorkerHttpClient.class") != null) {
            throw new IllegalStateException("Workspace worker fixture must run without root or API classes");
        }

        var context = SpringApplication.run(WorkspaceWorkerProcess.class, args);
        Files.createFile(Path.of(context.getEnvironment().getRequiredProperty("hgsdlc.workspace-fixture.ready-file")));
    }

    @Bean
    AgentProfile agentProfile(Environment environment) {
        return new WorkerProcessConfiguration().agentProfile(environment);
    }

    @Bean
    WorkspacePort workspacePort() {
        return new DefaultWorkspaceAdapter();
    }

    @Bean
    RunActivityRegistry workerRunActivities() {
        return new RunActivityRegistry();
    }

    @Bean
    WorkspaceRootProvider workspaceRootProvider(@Value("${hgsdlc.worker.workspace-root}") String workspaceRoot) {
        return () -> workspaceRoot;
    }

    @Bean(destroyMethod = "close")
    WorkerWorkspaceLease workspaceLease(@Value("${hgsdlc.worker.workspace-root}") Path root,
            @Value("${hgsdlc.worker.workspace-volume-id}") UUID volumeId,
            @Value("${hgsdlc.worker.id}") String workerId, WorkerRegistryRepository registry) throws IOException {
        var lease = WorkerWorkspaceLease.acquire(root, volumeId, workerId);
        try {
            var incumbent = registry.findByWorkerId(workerId);
            lease.bindWorkspace(incumbent.map(entry -> entry.registration().workspaceBindingId()).orElse(null),
                    incumbent.isPresent());
            return lease;
        } catch (IOException | RuntimeException | Error failure) {
            try {
                lease.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @Bean
    WorkerRegistrationSession workerRegistrationSession(@Value("${hgsdlc.worker.id}") String workerId,
            @Value("${hgsdlc.worker.endpoint}") URI endpoint,
            @Value("${hgsdlc.worker.workspace-root}") String workspaceRoot,
            WorkerRegistryRepository registry, WorkerWorkspaceLease lease) {
        return new WorkerRegistrationSession(new Identity(workerId, UUID.randomUUID()), endpoint, workspaceRoot,
                "split-http", registry, () -> 0, lease::verifyMountedVolume, () -> true, lease.workspaceBindingId());
    }

    @Bean
    ApplicationRunner registerWorkspaceFixture(WorkerRegistrationSession session, SettingsRepository settings) {
        return args -> {
            // The test stops the previous worker before this replacement takes the workspace lease.
            session.registerStarting();
            long revision = Long.parseLong(settings.findById("_internal.settings_revision")
                    .orElseThrow().getSettingValue());
            if (!session.acknowledgeSettings(revision, 0) || !session.publishReady(revision, identity -> true)) {
                throw new IllegalStateException("Could not register the isolated workspace fixture");
            }
        };
    }
}
