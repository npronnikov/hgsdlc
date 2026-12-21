package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestContextManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpDeferredCleanup;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.adapters.plugin.assistant.GateConversationAcpAdapter;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceService;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudge;
import ru.hgd.sdlc.application.execution.port.out.LocalRunCodeReader;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricQueryService;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.scheduler.SchedulerEngine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestSchedulerJobSelectionConfiguration.class)
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api",
        "hgsdlc.scheduler.enabled=true",
        "test.scheduler.jobs=run-schedule-dispatch,assistant-chat-expiry,catalog-pr-queue"
})
@ActiveProfiles("test")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@DirtiesContext
@Testcontainers(disabledWithoutDocker = true)
class ApiRoleContextTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");
    private static final String TEMP_DIRECTORY_PROPERTY = "java.io.tmpdir";
    private static Path tempDirectory;
    private static Path orphanWorkspace;
    private static String previousTempDirectory;

    @Autowired
    ApplicationContext context;
    @Autowired
    JdbcTemplate jdbc;

    @DynamicPropertySource
    static void prepareFixturesBeforeContextStarts(DynamicPropertyRegistry registry) throws IOException {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);

        tempDirectory = Files.createTempDirectory("hgsdlc-api-role-test-");
        orphanWorkspace = Files.createDirectory(tempDirectory.resolve("hgsdlc-assistant-orphan"));
        previousTempDirectory = System.setProperty(TEMP_DIRECTORY_PROPERTY, tempDirectory.toString());
    }

    @AfterAll
    static void deleteWorkspaceFixture() throws IOException {
        try {
            new TestContextManager(ApiRoleContextTest.class).getTestContext()
                    .markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
        } finally {
            if (orphanWorkspace != null) {
                System.setProperty(TEMP_DIRECTORY_PROPERTY, previousTempDirectory);
                Files.deleteIfExists(orphanWorkspace);
                Files.deleteIfExists(tempDirectory);
            }
        }
    }

    @Test
    void apiKeepsMvcWithoutWorkerBackgroundTasks() {
        assertThat(context.containsBean("runtimeRecoveryInitializer")).isFalse();
        assertThat(context.containsBean("acpCapacityScheduler")).isFalse();
        assertThat(context.getBeansOfType(OwnedRunStartupRecovery.class)).isEmpty();
        assertThat(context.getBeansOfType(WorkerRegistrationSession.class)).isEmpty();
        for (Class<?> service : List.of(AcpProcessLauncher.class, AcpProcessManager.class, AcpDeferredCleanup.class,
                AcpRuntimeAdapter.class, AssistantAcpAdapter.class, AssistantAcpSessionStore.class,
                GateConversationAcpAdapter.class, GateAskService.class, OwnedAcpAttemptStart.class,
                OwnedStepTransitions.class, DebugContinuationService.class, OwnedBenchmarkDispatcher.class,
                OwnedBenchmarkEvidenceService.class,
                OwnedBenchmarkGateDispatch.class, OwnedBenchmarkJudge.class, OwnedRunDispatcher.class,
                LocalRunCodeReader.class, ProcessExecutionPort.class)) {
            assertThat(context.getBeansOfType(service)).as(service.getSimpleName()).isEmpty();
        }
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).hasSize(1);
        assertThat(context.getBeansOfType(WorkerWorkspaceCleanupJob.class)).isEmpty();
        assertThat(context.getBeansOfType(ServerMetricSamplerJob.class)).isEmpty();
        assertThat(context.getBeansOfType(SystemMetricsPort.class)).isEmpty();
        assertThat(context.getBeansOfType(ServerMetricQueryService.class)).hasSize(1);
        assertThat(context.getBeansOfType(RuntimeExecutorSizing.class)).isEmpty();
        // роли, владеющие сессиями входа, раз в минуту записывают истёкшие сессии в журнал действий
        assertThat(context.getBean(JobRegistry.class).registrations()).extracting(registration -> registration.job().name())
                .containsExactly("session-expiry-sweep");
        assertThat(context.getBeansOfType(SchedulerEngine.class)).hasSize(1);
        assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                .extracting(ScheduledJobHandler::job)
                .contains(SchedulerJobName.ASSISTANT_CHAT_EXPIRY, SchedulerJobName.CATALOG_PR_QUEUE,
                        SchedulerJobName.RUN_SCHEDULE_DISPATCH)
                .allSatisfy(job -> assertThat(job.scope()).isEqualTo(SchedulerJobName.Scope.GLOBAL));
        assertThat(context.getBeansOfType(ScheduledTaskHolder.class)).allSatisfy((name, holder) ->
                assertThat(holder.getScheduledTasks()).isEmpty());
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workers", Long.class)).isZero();
        assertThat(context.getBean("applicationTaskExecutor")).isInstanceOf(AsyncTaskExecutor.class);
        assertThat(context.getBeansOfType(StaticFrontendController.class)).isEmpty();
    }

    @Test
    void apiStartupDoesNotRemoveAssistantWorkspaces() {
        assertThat(orphanWorkspace).isDirectory();
    }
}
