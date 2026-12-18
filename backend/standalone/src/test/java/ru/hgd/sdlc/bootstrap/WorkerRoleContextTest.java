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
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchWorker;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.scheduler.SchedulerEngine;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=worker"
})
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class WorkerRoleContextTest {
    @Autowired
    ApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Test
    void splitWorkerDoesNotRunGlobalStartupRecovery() {
        assertThat(context.getBeansOfType(RuntimeRecoveryInitializer.class)).isEmpty();
        assertThat(context.getBeansOfType(RuntimeCommandService.class)).isEmpty();
        assertThat(context.getBeansOfType(ExternalGatePollingWorker.class)).isEmpty();
        assertThat(context.getBeansOfType(OwnedRunStartupRecovery.class)).hasSize(1);
        assertThat(context.getBean(WorkerRegistrationSession.class).acceptsWork()).isTrue();
    }

    @Test
    void workerStartsRuntimeWithoutPublicRoutesOrDataSeeders() {
        assertThat(context.getBeansOfType(RuntimeRecoveryInitializer.class)).isEmpty();
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
        assertThat(context.getBeansOfType(SchedulerEngine.class)).isEmpty();
        assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).isEmpty();
        assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name())
                .containsExactlyInAnyOrder("acp-deferred-cleanup", "acp-process-sweep",
                        "assistant-acp-session-sweep", "server-metric-sample", "workspace-cleanup-queue",
                        "worker-heartbeat", "worker-run-queue");
        assertThat(context.getBeansOfType(AcpProcessSweeper.class)).hasSize(1);
        assertThat(context.getBeansOfType(AcpCapacityScheduler.class)).isEmpty();
        assertThat(context.getBeansOfType(ExternalGateDispatchWorker.class)).isEmpty();
        assertThat(context.getBeansOfType(ProcessExecutionPort.class)).hasSize(1);
        assertThat(context.getBeansOfType(LocalRunCodeReader.class)).hasSize(1);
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
