package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationEvents;
import ru.hgd.sdlc.adapters.http.auth.SecurityChainExtension;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpDeferredCleanup;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.scheduler.SchedulerEngine;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = WorkerApplication.class, properties = {
        "hgsdlc.application.role=worker", "hgsdlc.worker.cleanup-enabled=false", "HGSDLC_WORKER_CLEANUP_ENABLED=false",
        // база журнала действий недоступна: у worker её нет, и на запуск это не влияет
        "user-audit.store.url=jdbc:postgresql://127.0.0.1:1/unreachable"
})
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class WorkerRoleContextTest {
    @Autowired
    ApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    /** Журнала действий в роли worker нет и без планировщика: у общей security-цепочки ни слушателя, ни расширений журнала. */
    @Test
    void workerChainCarriesNoJournalListenerAndNoJournalFilters() {
        assertThat(context.getBeanProvider(AuthenticationEvents.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(SecurityChainExtension.class).getIfAvailable()).isNull();
    }

    @Test
    void splitWorkerDoesNotRunGlobalStartupRecovery() {
        assertThat(context.containsBean("runtimeRecoveryInitializer")).isFalse();
        assertThat(context.containsBean("runtimeCommandService")).isFalse();
        assertThat(context.containsBean("externalGatePollingWorker")).isFalse();
        assertThat(context.getBeansOfType(OwnedRunStartupRecovery.class)).hasSize(1);
        assertThat(context.getBean(WorkerRegistrationSession.class).acceptsWork()).isTrue();
    }

    @Test
    void workerStartsRuntimeWithoutPublicRoutesOrDataSeeders() {
        assertThat(context.containsBean("runtimeRecoveryInitializer")).isFalse();
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
        assertThat(context.getBeansOfType(AgentMcpConfigRenderer.class)).isEmpty();
        assertThat(context.getBeansOfType(SchedulerEngine.class)).isEmpty();
        assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).isEmpty();
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).isEmpty();
        assertThat(context.getBeansOfType(ScheduledJobHandler.class)).isEmpty();
        assertThat(context.containsBean("workerWorkspaceCleanupJob")).isTrue();
        assertThat(context.containsBean("workerWorkspaceCleanupSchedule")).isFalse();
        assertThat(context.containsBean("workerWorkspaceCleanupExecutor")).isTrue();
        assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name())
                .containsExactlyInAnyOrder("acp-deferred-cleanup", "mcp-diagnostic-cleanup",
                        "server-metric-sample", "workspace-cleanup-queue",
                        "worker-heartbeat", "worker-run-queue");
        for (Class<?> service : List.of(AcpProcessLauncher.class, AcpProcessManager.class, AcpDeferredCleanup.class,
                AcpRuntimeAdapter.class, AssistantAcpAdapter.class, AssistantAcpSessionStore.class,
                GateConversationAcpAdapter.class, GateAskService.class, OwnedAcpAttemptStart.class,
                OwnedStepTransitions.class, DebugContinuationService.class, OwnedBenchmarkDispatcher.class,
                OwnedBenchmarkEvidenceService.class,
                OwnedBenchmarkGateDispatch.class, OwnedBenchmarkJudge.class, OwnedRunDispatcher.class,
                LocalRunCodeReader.class, ProcessExecutionPort.class)) {
            assertThat(context.getBeansOfType(service)).as(service.getSimpleName()).hasSize(1);
        }
        assertThat(context.containsBean("acpCapacityScheduler")).isFalse();
        assertThat(context.containsBean("externalGateDispatchWorker")).isFalse();
        assertThat(context.getBeansOfType(SeedUserInitializer.class)).isEmpty();
        assertThat(context.getBeansOfType(InitialAdminBootstrap.class)).isEmpty();
        assertThat(context.getBeansOfType(CatalogSettingsSeedInitializer.class)).isEmpty();
        assertThat(context.getBeansOfType(StaticFrontendController.class)).isEmpty();
        assertThat(mappings.getHandlerMethods().values())
                .anyMatch(handler -> handler.getBeanType().equals(WorkerRunWorkspaceReadController.class));
        assertThat(mappings.getHandlerMethods().entrySet())
                .filteredOn(mapping -> mapping.getKey().getPatternValues()
                        .contains("/internal/worker/runs/{runId}/confirm-gate-context"))
                .singleElement().satisfies(mapping ->
                        assertThat(mapping.getValue().getBeanType()).isEqualTo(WorkerGateContextController.class));
        assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                handler.getBeanType().getPackageName().startsWith("ru.hgd.sdlc.adapters.rest."));
    }
}
