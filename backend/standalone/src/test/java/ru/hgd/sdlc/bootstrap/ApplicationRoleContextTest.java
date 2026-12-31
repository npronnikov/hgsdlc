package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.TransientDataAccessResourceException;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.service.RunWorkerWakeRouter;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApplicationRoleContextTest {
    @Test
    void apiWakeResolvesTheAssignedWorkerThroughTheRegistry() {
        var registry = mock(WorkerRegistryRepository.class);
        var queue = mock(RunWorkerQueueRepository.class);
        UUID runId = UUID.randomUUID();
        when(queue.findOwner(runId)).thenReturn(Optional.of("worker-0"));
        new ApplicationContextRunner().withUserConfiguration(WorkerOwnerReadConfiguration.class, RunWorkerApplicationService.class)
                .withPropertyValues("hgsdlc.application.role=api")
                .withBean(WorkerRegistryRepository.class, () -> registry)
                .withBean(RunWorkerQueueRepository.class, () -> queue)
                .withBean(SettingsRepository.class, () -> mock(SettingsRepository.class))
                .withBean(WorkerSessionQuery.class, () -> mock(WorkerSessionQuery.class))
                .withBean(AuthorizationViews.class, () -> mock(AuthorizationViews.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    assertThat(context.getBeansOfType(RunWorkerAdapter.class).values())
                            .singleElement().isInstanceOf(RunWorkerWakeRouter.class);
                    context.getBean(RunWorkerApplicationService.class).wakeAfterCommit(runId);
                    verify(queue).findOwner(runId);
                });
    }

    @Test
    void workerWakeUsesItsOwnedDispatcher() {
        UUID runId = UUID.randomUUID();
        var dispatcher = mock(OwnedRunDispatcher.class);
        new ApplicationContextRunner().withUserConfiguration(WorkerWakeConfiguration.class, RunWorkerApplicationService.class)
                .withPropertyValues("hgsdlc.application.role=worker")
                .withBean(OwnedRunDispatcher.class, () -> dispatcher)
                .withBean(AuthorizeUseCase.class, () -> mock(AuthorizeUseCase.class))
                .run(context -> {
                    assertThat(context.getBeansOfType(RunWorkerAdapter.class).values()).hasSize(2).contains(dispatcher);
                    assertThat(context.getBean(RunWorkerAdapter.class)).isSameAs(context.getBean("localOwnedRunWakeAdapter"));
                    context.getBean(RunWorkerApplicationService.class).wakeAfterCommit(runId);
                    verify(dispatcher).wake(runId);
                });
    }

    @Test
    void apiLoadsWorkerRoutesOnDemandAndRecoversAfterRegistryFailure() {
        var registry = mock(WorkerRegistryRepository.class);
        var settings = mock(SettingsRepository.class);
        var replacement = new Route(new Identity("worker-0", UUID.randomUUID()),
                URI.create("http://worker-0.replaced:8080"), State.DRAINING);
        when(registry.findRoutes())
                .thenThrow(new TransientDataAccessResourceException("Registry temporarily unavailable"))
                .thenReturn(List.of(replacement));
        new ApplicationContextRunner().withUserConfiguration(WorkerOwnerReadConfiguration.class)
                .withPropertyValues("hgsdlc.application.role=api")
                .withBean(WorkerRegistryRepository.class, () -> registry)
                .withBean(RunWorkerQueueRepository.class, () -> mock(RunWorkerQueueRepository.class))
                .withBean(SettingsRepository.class, () -> settings)
                .withBean(WorkerSessionQuery.class, () -> mock(WorkerSessionQuery.class))
                .withBean(AuthorizationViews.class, () -> mock(AuthorizationViews.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    verifyNoInteractions(registry);
                    var routes = context.getBean(WorkerRouteDirectory.class);
                    assertThatThrownBy(() -> routes.lookup("worker-0"))
                            .isInstanceOf(TransientDataAccessResourceException.class);
                    assertThat(routes.lookup("worker-0")).contains(replacement);
                });
    }

    @Test
    void unknownRoleFailsBeforeTheApplicationStarts() {
        assertThatThrownBy(() -> {
            try (var context = StandaloneTestEnvironment.application(HgdSdlcApplication.class)
                    .run("--server.port=0", "--hgsdlc.application.role=unknown")) {
                // Close the context if role validation failed to stop startup.
            }
        }).hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasStackTraceContaining("hgsdlc.application.role")
                .hasStackTraceContaining("standalone, api, worker");
    }

    @Test
    void fullContextBuildersRejectIncompatibleRolesBeforeStartup() {
        assertThatThrownBy(() -> StandaloneTestEnvironment.application(ApiApplication.class)
                .run("--hgsdlc.application.role=worker"))
                .hasMessageContaining("ApiApplication requires hgsdlc.application.role=api");
        assertThatThrownBy(() -> StandaloneTestEnvironment.application(WorkerApplication.class)
                .run("--hgsdlc.application.role=api"))
                .hasMessageContaining("WorkerApplication requires hgsdlc.application.role=worker");
        assertThatThrownBy(() -> StandaloneTestEnvironment.application(HgdSdlcApplication.class)
                .run("--hgsdlc.application.role=worker"))
                .hasMessageContaining("HgdSdlcApplication requires hgsdlc.application.role=standalone");
    }

    @ParameterizedTest
    @ValueSource(strings = {"api", "worker", "unknown"})
    void standaloneProductionMainRejectsUnsupportedRolesBeforeStartup(String role, @TempDir Path temp) {
        Path workspace = temp.resolve("rejected-workspace");
        String message = "unknown".equals(role)
                ? "hgsdlc.application.role must be one of standalone, api, worker"
                : "HgdSdlcApplication requires hgsdlc.application.role=standalone";
        assertThatThrownBy(() -> HgdSdlcApplication.main(new String[] {
                "--hgsdlc.application.role=" + role, "--spring.profiles.active=test", "--server.port=0",
                "--hgsdlc.worker.workspace-root=" + workspace,
                "--spring.datasource.url=jdbc:h2:mem:rejected-standalone-role;MODE=PostgreSQL",
                "--spring.liquibase.enabled=false", "--spring.sql.init.mode=never"
        })).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
        assertThat(workspace).doesNotExist();
    }

}
