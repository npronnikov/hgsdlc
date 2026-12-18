package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.net.URI;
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
        var standalone = mock(RunWorkerAdapter.class);
        UUID runId = UUID.randomUUID();
        when(queue.findOwner(runId)).thenReturn(Optional.of("worker-0"));
        new ApplicationContextRunner().withUserConfiguration(WorkerOwnerReadConfiguration.class, RunWorkerApplicationService.class)
                .withPropertyValues("hgsdlc.application.role=api")
                .withBean("standaloneWorker", RunWorkerAdapter.class, () -> standalone)
                .withBean(WorkerRegistryRepository.class, () -> registry)
                .withBean(RunWorkerQueueRepository.class, () -> queue)
                .withBean(SettingsRepository.class, () -> mock(SettingsRepository.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(context -> {
                    context.getBean(RunWorkerApplicationService.class).wakeAfterCommit(runId);
                    verify(queue).findOwner(runId);
                    verifyNoInteractions(standalone);
                });
    }

    @Test
    void workerWakeUsesItsOwnedDispatcher() {
        UUID runId = UUID.randomUUID();
        var dispatcher = mock(OwnedRunDispatcher.class);
        var standalone = mock(RunWorkerAdapter.class);
        new ApplicationContextRunner().withUserConfiguration(WorkerWakeConfiguration.class, RunWorkerApplicationService.class)
                .withPropertyValues("hgsdlc.application.role=worker")
                .withBean("standaloneWorker", RunWorkerAdapter.class, () -> standalone)
                .withBean(OwnedRunDispatcher.class, () -> dispatcher)
                .withBean(AuthorizeUseCase.class, () -> mock(AuthorizeUseCase.class))
                .run(context -> {
                    context.getBean(RunWorkerApplicationService.class).wakeAfterCommit(runId);
                    verify(dispatcher).wake(runId);
                    verifyNoInteractions(standalone);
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
    void benchmarkExecutionComponentsAreExcludedFromTheApiRole() throws Exception {
        var filter = new ApplicationRoleComponentFilter();
        var readers = new SimpleMetadataReaderFactory();
        filter.setEnvironment(new MockEnvironment().withProperty("hgsdlc.application.role", "api"));
        var services = List.of(OwnedBenchmarkDispatcher.class, OwnedBenchmarkEvidenceService.class,
                OwnedBenchmarkGateDispatch.class, OwnedBenchmarkJudge.class);
        for (Class<?> service : services) {
            assertThat(filter.match(readers.getMetadataReader(service.getName()), readers))
                    .as(service.getSimpleName()).isTrue();
        }

        filter.setEnvironment(new MockEnvironment().withProperty("hgsdlc.application.role", "worker"));
        for (Class<?> service : services) {
            assertThat(filter.match(readers.getMetadataReader(service.getName()), readers))
                    .as(service.getSimpleName()).isFalse();
        }
    }

    @Test
    void scannerPreservesPhysicalRoleIsolationAndExplicitSchedulerRegistration() throws Exception {
        var filter = new ApplicationRoleComponentFilter();
        var readers = new SimpleMetadataReaderFactory();
        var localServices = List.of(AssistantAcpAdapter.class, AssistantAcpSessionStore.class,
                GateConversationAcpAdapter.class, GateAskService.class, OwnedAcpAttemptStart.class,
                DebugContinuationService.class);
        var schedule = readers.getMetadataReader(RunScheduleDispatchJob.class.getName());

        for (String role : List.of("api", "worker", "standalone")) {
            for (String schedulerEnabled : List.of("true", "false")) {
                filter.setEnvironment(new MockEnvironment()
                        .withProperty("hgsdlc.application.role", role)
                        .withProperty("hgsdlc.scheduler.enabled", schedulerEnabled));
                assertThat(filter.match(schedule, readers)).as("schedule handler in %s", role).isTrue();
                for (Class<?> service : localServices) {
                    assertThat(filter.match(readers.getMetadataReader(service.getName()), readers))
                            .as("%s in %s", service.getSimpleName(), role).isEqualTo("api".equals(role));
                }
            }
        }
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

}
