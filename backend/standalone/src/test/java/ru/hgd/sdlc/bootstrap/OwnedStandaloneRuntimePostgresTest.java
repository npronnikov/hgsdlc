package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkCommandController;
import ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.scheduler.SchedulerEngine;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledOnOs(OS.MAC)
@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles({"test", "test-v2"})
@AutoConfigureMockMvc
@DirtiesContext
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.worker.execution-profile-key=local", "hgsdlc.worker.endpoint=http://127.0.0.1:8080",
        "hgsdlc.scheduler.enabled=true", "hgsdlc.scheduler.jobs=benchmark-report,run-schedule-dispatch"
})
class OwnedStandaloneRuntimePostgresTest extends RuntimeIntegrationTestBase {
    private static final UUID VOLUME_ID = UUID.randomUUID();

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    static Path volume;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), VOLUME_ID.toString());
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.migrate(dataSource);
        WorkerSchemaTestDatabase.setQueuePollInterval(dataSource, Duration.ofMillis(250));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
        registry.add("hgsdlc.worker.workspace-volume-id", VOLUME_ID::toString);
    }

    @Autowired
    WorkerRegistryRepository registry;

    @Autowired
    WorkerProcessConfiguration.WorkerProcessResources resources;

    @Autowired
    ApplicationContext context;

    @Test
    void restartKeepsCurrentSchemaAndVolumeInADisposablePostgresDatabase() throws Exception {
        String name = "restart_" + UUID.randomUUID().toString().replace("-", "");
        var administrator = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword()));
        administrator.execute("CREATE DATABASE " + name);
        String database = POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + name);
        var dataSource = new DriverManagerDataSource(database, POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        Path workspace = Files.createDirectory(tempDir.resolve("restart-volume"));
        try {
            WorkerRegistryRepository.Identity original;
            List<Map<String, Object>> markers;
            String volumeMarker;
            var first = StandaloneTestEnvironment.startPersistentContext(database, POSTGRES.getUsername(), POSTGRES.getPassword(), workspace);
            var firstLease = first.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (first) {
                assertThat(first.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
                original = first.getBean(WorkerRegistrationSession.class).identity();
                assertThat(original.workerId()).isEqualTo("worker_solo");
                assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isTrue();
                markers = jdbc.queryForList("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE '%worker_execution_v2%' ORDER BY setting_key");
                assertThat(markers).hasSize(3);
                volumeMarker = Files.readString(workspace.resolve(".hgsdlc-volume-id"));
            } finally {
                firstLease.close();
            }
            var second = StandaloneTestEnvironment.startPersistentContext(database, POSTGRES.getUsername(), POSTGRES.getPassword(), workspace);
            var secondLease = second.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (second) {
                assertThat(second.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
                var replacement = second.getBean(WorkerRegistrationSession.class);
                assertThat(replacement.acceptsWork()).isTrue();
                assertThat(replacement.identity().workerId()).isEqualTo(original.workerId());
                assertThat(replacement.identity().incarnationId()).isNotEqualTo(original.incarnationId());
                assertThat(jdbc.queryForList("SELECT worker_id FROM run_workers", String.class)).containsExactly("worker_solo");
                assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isTrue();
                assertThat(jdbc.queryForList("SELECT setting_key, setting_value FROM system_settings WHERE setting_key LIKE '%worker_execution_v2%' ORDER BY setting_key"))
                        .isEqualTo(markers);
                assertThat(Files.readString(workspace.resolve(".hgsdlc-volume-id"))).isEqualTo(volumeMarker);
            } finally {
                secondLease.close();
            }
        } finally {
            administrator.execute("DROP DATABASE " + name);
        }
    }

    @Test
    void benchmarkCommandsAndReportTimerUseSharedComponents() {
        var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        assertThat(mappings.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType() == BenchmarkCommandController.class)
                .filter(entry -> entry.getKey().getMethodsCondition().getMethods().contains(RequestMethod.POST))
                .flatMap(entry -> entry.getKey().getPatternValues().stream()))
                .containsExactlyInAnyOrder(
                        "/api/benchmark/runs/{id}/cases/{caseId}/cancel",
                        "/api/benchmark/runs/{id}/cases/{caseId}/judge/retry",
                        "/api/benchmark/runs/{id}/recommendations/{recommendationId}/decisions");
        assertThat(context.getBeansOfType(WorkerBenchmarkReportTimer.class)).isEmpty();
        assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                .filteredOn(handler -> handler.job() == SchedulerJobName.BENCHMARK_REPORT)
                .hasSize(1);
        assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name())
                .doesNotContain("benchmark-judge", "benchmark-report");
    }

    @Test
    void publicLaunchAndStopUseTheEmbeddedOwnerAndManagedProcess() throws Exception {
        assertThat(context.getBeansOfType(RuntimeRecoveryInitializer.class)).isEmpty();
        assertThat(context.getBeansOfType(ServerMetricSamplerJob.class)).hasSize(1);
        assertThat(context.getBeansOfType(AcpCapacityScheduler.class)).isEmpty();
        assertThat(context.getBeansOfType(AcpProcessManager.class)).hasSize(1);
        assertThat(context.getBeansOfType(AcpProcessSweeper.class)).hasSize(1);
        assertThat(context.getBean(JobRegistry.class).registrations())
                .extracting(registration -> registration.job().name())
                .containsExactlyInAnyOrder("acp-process-sweep", "acp-deferred-cleanup", "assistant-acp-session-sweep",
                        "server-metric-sample", "workspace-cleanup-queue", "worker-heartbeat", "worker-run-queue")
                .doesNotContain("api-key-cleanup", "worker-stale-heartbeat-sweep", "worker-route-refresh",
                        "worker-external-gate-queue", "run-workspace-retention", "worker-operator-shutdown",
                        "worker-failure-snapshot-recovery", "external-adapter-secret-cleanup",
                        "worker-settings-poll", "worker-model-discovery");
        assertThat(context.getBeansOfType(SchedulerEngine.class)).hasSize(1);
        assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).hasSize(1);
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).hasSize(1);
        assertThat(context.getBeansOfType(WorkerWorkspaceCleanupJob.class))
                .containsOnlyKeys("workerWorkspaceCleanupJob");
        var identity = resources.processes().identity();
        assertThat(identity.workerId()).isEqualTo("worker_solo");
        assertThat(jdbcTemplate.queryForList("SELECT worker_id FROM run_workers", String.class))
                .containsExactly("worker_solo");
        assertThat(registry.findByWorkerId(identity.workerId()).orElseThrow().state()).isEqualTo(State.READY);
        var remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(volume, remote);
        Long desired = jdbcTemplate.queryForObject("""
                SELECT CAST(setting_value AS BIGINT) FROM system_settings
                WHERE setting_key = '_internal.settings_revision'
                """, Long.class);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(registry.findByWorkerId(identity.workerId()).orElseThrow().settingsAppliedRevision())
                        .isEqualTo(desired));
        var project = createProject(remote);
        var flow = createPublishedFlow("owned-standalone", runningCommandFlow(), "command");
        String credential = loginFresh("admin", "admin");
        String token = "Bearer " + credential;
        String response = mockMvc.perform(post("/api/runs").header("Authorization", token)
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Exercise owned Stop",
                                "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID runId = UUID.fromString(objectMapper.readTree(response).path("data").path("run_id").asText());
        var tickets = new LaunchTicketStore(resources.lease().launchDirectory(), VOLUME_ID,
                identity.workerId(), objectMapper);

        try {
            awaitCommandTicket(tickets, runId, identity);
            assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id = ?", String.class, runId))
                    .isEqualTo(identity.workerId());
        } finally {
            mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", token))
                    .andExpect(status().isAccepted());
            waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.CANCELLED);
        }
        assertThat(tickets.readAll()).noneMatch(ticket -> ticket.runId().equals(runId));

        UUID shutdownRunId = createRunViaApi(credential, project.getId(), flow.getCanonicalName(),
                "Exercise worker shutdown", "isolated_attempt_sessions", null);
        waitForRunStatus(shutdownRunId, Duration.ofSeconds(15), RunStatus.RUNNING);
        awaitCommandTicket(tickets, shutdownRunId, identity);
        mockMvc.perform(post("/api/runtime/server-state/workers/shutdown").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("worker_id", identity.workerId(),
                                "incarnation_id", identity.incarnationId()))))
                .andExpect(status().isAccepted());
        waitForRunStatus(shutdownRunId, Duration.ofSeconds(15), RunStatus.CANCELLED);
        assertThat(runRepository.findById(shutdownRunId).orElseThrow().getErrorCode())
                .isEqualTo("WORKER_OPERATOR_SHUTDOWN");
        await().atMost(Duration.ofSeconds(15)).until(() ->
                registry.findOperatorShutdown(identity).orElseThrow().completed());
        assertThat(tickets.readAll()).isEmpty();
        assertThat(registry.heartbeat(identity, 1)).isFalse();
        mockMvc.perform(get("/api/runtime/server-state/workers").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.workers[0].shutdown_state").value("STOPPED"));
        mockMvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    private void awaitCommandTicket(LaunchTicketStore tickets, UUID runId, WorkerRegistryRepository.Identity identity) {
        Path launchDirectory = resources.lease().launchDirectory().toAbsolutePath().normalize();
        await().atMost(Duration.ofSeconds(15))
                .ignoreExceptionsMatching(failure -> isRetiredTicket(failure, launchDirectory))
                .until(() -> tickets.readAll().stream().anyMatch(ticket ->
                        ticket.runId().equals(runId) && ticket.incarnationId().equals(identity.incarnationId())
                                && ticket.workingDirectory().startsWith(resources.root())
                                && ticket.stdoutPath() != null && ticket.stdoutPath().endsWith("command.stdout.log")));
    }

    private static boolean isRetiredTicket(Throwable failure, Path launchDirectory) {
        if (!(failure instanceof NoSuchFileException missing) || missing.getFile() == null) {
            return false;
        }
        // Short-lived Git commands can retire their ticket between listing and opening it.
        Path ticket = Path.of(missing.getFile()).toAbsolutePath().normalize();
        return launchDirectory.equals(ticket.getParent()) && ticket.getFileName().toString().endsWith(".json");
    }

    private String runningCommandFlow() {
        return """
                id: owned-standalone
                version: "1.0"
                canonical_name: owned-standalone@1.0
                title: Owned standalone test
                status: published
                start_node_id: command
                failure_node_id: complete
                nodes:
                  - id: command
                    title: Run until Stop
                    type: command
                    instruction: exec sleep 120
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
    }
}
