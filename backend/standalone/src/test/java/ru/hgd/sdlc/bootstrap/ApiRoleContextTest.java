package ru.hgd.sdlc.bootstrap;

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
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricQueryService;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api"
})
@ActiveProfiles({"test", "test-v2"})
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ApiRoleContextTest {
    private static final String DATABASE = "jdbc:h2:mem:hgsdlc_api_role;DB_CLOSE_DELAY=-1;MODE=PostgreSQL";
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
        WorkerSchemaTestDatabase.migrate(DATABASE, "sa", "");
        registry.add("spring.datasource.url", () -> DATABASE);

        tempDirectory = Files.createTempDirectory("hgsdlc-api-role-test-");
        orphanWorkspace = Files.createDirectory(tempDirectory.resolve("hgsdlc-assistant-orphan"));
        previousTempDirectory = System.setProperty(TEMP_DIRECTORY_PROPERTY, tempDirectory.toString());
    }

    @AfterAll
    static void deleteWorkspaceFixture() throws IOException {
        if (orphanWorkspace != null) {
            System.setProperty(TEMP_DIRECTORY_PROPERTY, previousTempDirectory);
            Files.deleteIfExists(orphanWorkspace);
            Files.deleteIfExists(tempDirectory);
        }
    }

    @Test
    void apiKeepsMvcWithoutWorkerBackgroundTasks() {
        assertThat(context.getBeansOfType(RuntimeRecoveryInitializer.class)).isEmpty();
        assertThat(context.getBeansOfType(AcpCapacityScheduler.class)).isEmpty();
        assertThat(context.getBeansOfType(AcpProcessSweeper.class)).isEmpty();
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).isEmpty();
        assertThat(context.getBeansOfType(RunWorkspaceCleanupJob.class)).isEmpty();
        assertThat(context.getBeansOfType(ServerMetricSamplerJob.class)).isEmpty();
        assertThat(context.getBeansOfType(SystemMetricsPort.class)).isEmpty();
        assertThat(context.getBeansOfType(ServerMetricQueryService.class)).hasSize(1);
        assertThat(context.getBeansOfType(RuntimeExecutorSizing.class)).isEmpty();
        assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name()).containsExactly("worker-route-refresh");
        assertThat(context.getBeansOfType(ScheduledTaskHolder.class)).allSatisfy((name, holder) -> {
            if ("workerOwnerRouteRefresh".equals(name)) {
                assertThat(holder.getScheduledTasks()).hasSize(1);
            } else {
                assertThat(holder.getScheduledTasks()).isEmpty();
            }
        }).containsKey("workerOwnerRouteRefresh");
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
