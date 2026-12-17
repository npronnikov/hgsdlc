package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateContextController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerRunWorkspaceReadController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchWorker;
import ru.hgd.sdlc.application.externalgate.service.ExternalGatePollingWorker;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=worker",
        "spring.datasource.url=jdbc:h2:mem:hgsdlc_worker_role;MODE=PostgreSQL"
})
@ActiveProfiles("test")
class WorkerRoleContextTest {
    @Autowired
    ApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Autowired
    RuntimeRecoveryInitializer recovery;

    // The legacy fixture has no managed worker registration for the cleanup controller.
    @MockBean
    WorkerRegistrationSession registration;

    @SpyBean
    RuntimeCommandService commands;

    @MockBean
    ExternalGatePollingWorker gates;

    @Test
    void splitWorkerDoesNotRunGlobalStartupRecovery() {
        recovery.run(new DefaultApplicationArguments());
        verify(commands, never()).recoverActiveRuns();
        verify(gates, never()).recoverAfterRestart();
    }

    @Test
    void workerStartsRuntimeWithoutPublicRoutesOrDataSeeders() {
        assertThat(context.getBeansOfType(RuntimeRecoveryInitializer.class)).hasSize(1);
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
        assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name())
                .containsExactlyInAnyOrder("assistant-chat-expiry", "pr-queue",
                        "acp-deferred-cleanup", "acp-process-sweep", "mcp-diagnostic-cleanup",
                        "assistant-acp-session-sweep", "server-metric-sample", "worker-metric-prune");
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
