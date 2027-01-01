package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestContextManager;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.adapters.internal.worker.WorkerWorkspaceCleanupWakeRequest;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.adapters.internal.scheduler.HttpSchedulerWorkerDelivery;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerAdmissionAdapter;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthSessionCleanup;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.CopyOnWriteArrayList;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.postgresql.util.PSQLException;
import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import ru.hgd.sdlc.eventstream.RunEventFeed;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledOnOs({OS.LINUX, OS.MAC})
@EnabledIf("hasProcessSupervisor")
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "hgsdlc.application.role=api",
                "hgsdlc.worker.execution-profile-key=split-http"})
class WorkerSplitOwnerHttpPostgresTest extends RuntimeIntegrationTestBase {
    private static final String OWNER_FILE = "main/owner.txt";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = TestPostgres.migratedDatabase();

    static boolean hasProcessSupervisor() {
        return OS.MAC.isCurrentOs() || Files.isExecutable(supervisorPath());
    }

    private static Path supervisorPath() {
        return Path.of(System.getProperty("hgsdlc.process-supervisor.path",
                "/usr/local/bin/hgsdlc-process-supervisor")).toAbsolutePath();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort
    int apiPort;

    @Autowired
    ConfigurableApplicationContext apiContext;

    @Autowired
    WorkerRouteDirectory routes;

    @Autowired
    ApiKeyCommandUseCase apiKeyCommands;

    @Autowired
    WebhookUseCase webhooks;

    @SpyBean
    WorkerRegistryRepository registry;

    @SpyBean
    WorkerHttpClient ownerHttp;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void privateSchedulerTransportAcceptsOnePrScanOnTheRealWorkerRole() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("scheduler-api-workspace"), remote);
        String workerId = "scheduler-private-worker";
        Path root = Files.createDirectory(tempDir.resolve(workerId)).toRealPath();
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int internalPort;
        try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            internalPort = reservation.getLocalPort();
        }
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        try (var worker = startLocalOwner(workerId, root, volume, false, "worker",
                "--hgsdlc.scheduler.enabled=true",
                "--hgsdlc.scheduler.internal-port=" + internalPort, "--hgsdlc.scheduler.transport-key=" + key)) {
            var target = SchedulerTarget.worker(workerId, worker.identity().incarnationId());
            var journal = new JdbcSchedulerInvocationJournal(jdbcTemplate,
                    new DataSourceTransactionManager(Objects.requireNonNull(jdbcTemplate.getDataSource())),
                new SchedulerWorkerAdmissionAdapter(registry));
            var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, workerId, Instant.now());
            journal.createOrRead(task);
            journal.bindTarget(task.invocationId(), target);
            var protocol = new SchedulerHttpProtocol(key);
            var delivery = new HttpSchedulerWorkerDelivery(routes, protocol, internalPort);
            assertThat(worker.context().getBean(JobRegistry.class).registrations())
                    .extracting(registration -> registration.job().name())
                    .doesNotContain("pr-queue", "worker-external-gate-poll", "benchmark-dispatch",
                            "benchmark-evidence", "benchmark-judge");
            assertThat(delivery.execute(task, target).httpStatus()).isEqualTo(202);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(journal.find(task.invocationId()).orElseThrow().state()).isEqualTo(SchedulerExecutionState.SUCCEEDED));
            assertThat(delivery.execute(task, target).httpStatus()).isEqualTo(200);
            assertThat(journal.find(task.invocationId()).orElseThrow().attemptGeneration()).isEqualTo(1);

            int mainPort = ((WebServerApplicationContext) worker.context()).getWebServer().getPort();
            URI forbidden = URI.create("http://127.0.0.1:" + mainPort + SchedulerHttpProtocol.EXECUTE_PATH
                    .replace("{invocationId}", task.invocationId().toString()));
            var response = http.send(protocol.request(forbidden, "POST", task.invocationId(), target)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(403);
        }
    }

    @Test
    void restrictedWorkerRunsGateResumeAndStopWithoutAdministrativeWritePrivileges() throws Exception {
        String password = UUID.randomUUID().toString().replace("-", "") + "0123456789abcdef";
        provisionWorkerRole(password);
        var restricted = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "hgsdlc_worker", password));
        for (String table : List.of("assistant_agent_sessions", "assistant_context_turns")) {
            assertThat(restricted.update("INSERT INTO " + table + " SELECT * FROM " + table + " WHERE false")).isZero();
            assertThat(restricted.update("UPDATE " + table + " SET status=status WHERE false")).isZero();
            assertDenied(restricted, "DELETE FROM " + table + " WHERE false");
        }
        for (String forbidden : List.of(
                "UPDATE run_workers SET schedule_leader=true WHERE false",
                "UPDATE run_schedules SET next_fire_at=CURRENT_TIMESTAMP WHERE false",
                "UPDATE run_schedules SET pending_fire_at=CURRENT_TIMESTAMP WHERE false",
                "DELETE FROM worker_metric_samples WHERE false",
                "DELETE FROM benchmark_comparison_snapshots WHERE false",
                "UPDATE benchmark_recommendations SET reason='denied' WHERE false",
                "DELETE FROM benchmark_user_decisions WHERE false",
                "UPDATE benchmark_run_cases SET worker_id='other-owner' WHERE false",
                "UPDATE runs SET worker_id='other-owner' WHERE false",
                "DELETE FROM runs WHERE false",
                "UPDATE external_adapter_config SET config_yaml='denied' WHERE false",
                "DELETE FROM secret_store_entries WHERE false",
                "UPDATE system_settings SET setting_value='denied' WHERE false",
                "DELETE FROM assistant_conversations WHERE false",
                "DELETE FROM audit_events WHERE false",
                "DELETE FROM tags WHERE false",
                "DELETE FROM flows WHERE false",
                "DELETE FROM skills WHERE false",
                "DELETE FROM subagents WHERE false",
                "DELETE FROM scheduled_tasks WHERE false",
                "DELETE FROM users WHERE false",
                "SELECT token_hash FROM sessions WHERE false",
                "INSERT INTO sessions (id) SELECT id FROM sessions WHERE false",
                "UPDATE sessions SET expires_at=CURRENT_TIMESTAMP WHERE false",
                "DELETE FROM sessions WHERE false",
                "DELETE FROM idempotency_keys WHERE false",
                "DELETE FROM scheduler_job_executions WHERE false")) {
            assertDenied(restricted, forbidden);
        }
        var journal = new JdbcSchedulerInvocationJournal(jdbcTemplate,
                new DataSourceTransactionManager(Objects.requireNonNull(jdbcTemplate.getDataSource())),
                new SchedulerWorkerAdmissionAdapter(registry));
        var global = SchedulerTaskData.create(SchedulerJobName.RUN_SCHEDULE_DISPATCH, null, Instant.now());
        journal.createOrRead(global);
        assertThat(restricted.update("UPDATE scheduler_job_executions SET attempt_generation=999 WHERE invocation_id=?",
                global.invocationId())).isZero();
        assertThat(journal.find(global.invocationId()).orElseThrow().attemptGeneration()).isZero();

        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("restricted-api-workspace"), remote);
        setting("runtime.worker.queue-poll-interval", "1h");
        var project = createProject(remote);
        var flow = createPublishedFlow("restricted-worker-flow",
                waitingInputFlow().replace("split-http", "restricted-worker-flow"), "prepare");
        String token = loginOverHttp("admin", "admin");
        String workerId = "restricted-worker";
        Path root = Files.createDirectory(tempDir.resolve(workerId)).toRealPath();
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int internalPort;
        try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            internalPort = reservation.getLocalPort();
        }
        String schedulerKey = Base64.getEncoder().encodeToString(new byte[32]);
        var webhookServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        List<String> hookRequests = new CopyOnWriteArrayList<>();
        List<String> hookCredentials = new CopyOnWriteArrayList<>();
        webhookServer.createContext("/notify", exchange -> {
            hookRequests.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            hookCredentials.add(exchange.getRequestHeaders().getFirst("X-Test-Token"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        webhookServer.start();
        String webhookUri = "http://127.0.0.1:" + webhookServer.getAddress().getPort() + "/notify";
        webhooks.updateSettings(project.getId(), true);
        var webhook = webhooks.createOutbound(project.getId(), "completion", "Completion", webhookUri, "POST",
                "RUN_COMPLETED", "X-Test-Token", "worker-test-token");
        var brokenWebhook = webhooks.createOutbound(project.getId(), "broken-completion", "Broken completion", webhookUri, "POST",
                "RUN_COMPLETED", "X-Test-Token", "unavailable-token");
        jdbcTemplate.update("DELETE FROM secret_store_entries WHERE id=CAST(? AS UUID)",
                jdbcTemplate.queryForObject("SELECT secret_ref FROM outbound_hook WHERE id=?", String.class, brokenWebhook.id())
                        .substring("encdb://".length()));
        try (var worker = startLocalOwner(workerId, root, volume, false, "worker",
                "--spring.datasource.username=hgsdlc_worker", "--spring.datasource.password=" + password,
                "--hgsdlc.worker.operator-recovery-enabled=true", "--hgsdlc.scheduler.enabled=true",
                "--hgsdlc.scheduler.internal-port=" + internalPort,
                "--hgsdlc.scheduler.transport-key=" + schedulerKey)) {
            var owner = worker.identity();
            assertThat(worker.context().getBeansOfType(AuthCommandUseCase.class)).isEmpty();
            assertThat(worker.context().getBeansOfType(AuthSessionCleanup.class)).isEmpty();
            assertThat(worker.context().getBeansOfType(ApiKeyCommandUseCase.class)).isEmpty();
            assertThat(worker.context().getBeansOfType(ExternalAdapterConfigService.class)).isEmpty();
            var apiKey = apiKeyCommands.createApiKey("Worker auth test", Instant.now().plusSeconds(120),
                    Set.of(project.getId().toString()), "admin");
            assertThat(worker.context().getBean(ApiKeyQueryUseCase.class).authenticateApiKey(apiKey.plaintext()))
                    .isPresent();
            assertThat(jdbcTemplate.queryForMap("SELECT last_used_at FROM api_keys WHERE id=?", apiKey.key().getId())
                    .get("last_used_at")).isNull();
            var registration = worker.context().getBean(WorkerRegistryRepository.class).findByWorkerId(workerId).orElseThrow();
            assertThat(registration.registration().identity()).isEqualTo(owner);
            assertThat(registration.scheduleLeader()).isFalse();
            assertThat(worker.context().getBean(JdbcTemplate.class).queryForObject("SELECT current_user", String.class))
                    .isEqualTo("hgsdlc_worker");
            assertThat(worker.context().getBean(JobRegistry.class).registrations())
                    .extracting(jobRegistration -> jobRegistration.job().name()).doesNotContain("run-schedule-dispatch",
                            "benchmark-judge", "assistant-chat-expiry", "system-data-prune", "catalog-pr-queue");
            worker.context().getBean("ownedWorkerTimers", ScheduledTaskRegistrar.class).destroy();
            UUID run = launch(token, project.getId(), flow.getCanonicalName());
            waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
            assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, run)).isEqualTo(workerId);
            var identity = Map.of("worker_id", workerId, "incarnation_id", UUID.randomUUID());
            assertThat(request(port(worker.context()), "POST", "/internal/worker/runs/" + run + "/wake",
                    token, identity, null).statusCode()).isEqualTo(409);

            // The calendar is owned by API; the actual Worker transition must retain its last-Run status update.
            var scheduleRequest = Map.of("project_id", project.getId(), "flow_canonical_name", flow.getCanonicalName(),
                    "target_branch", "main", "feature_request", "restricted calendar", "publish_mode", "local",
                    "ai_session_mode", "isolated_attempt_sessions", "gate_mode", "require_all_gates",
                    "cron_expr", "0 0 * * * *", "timezone", "UTC", "overlap_strategy", "queue_one");
            var scheduleResponse = data(request("POST", "/api/run-schedules", token, scheduleRequest, null), 201);
            UUID schedule = UUID.fromString(scheduleResponse.path("id").asText());
            jdbcTemplate.update("UPDATE run_schedules SET last_run_id=?,last_run_status='WAITING_GATE' WHERE id=?", run, schedule);
            jdbcTemplate.update("UPDATE runs SET schedule_id=? WHERE id=?", schedule, run);

            var gate = gateSnapshot(run);
            UUID gateId = (UUID) gate.get("id");
            JsonNode artifact = objectMapper.readTree(gate.get("payload_json").toString())
                    .path("human_input_artifacts").get(0);
            var answer = Map.of("artifact_key", artifact.path("artifact_key").asText(),
                    "path", artifact.path("path").asText(), "scope", artifact.path("scope").asText(),
                    "content_base64", "cmVzdHJpY3RlZCBhbnN3ZXI=");
            var submission = Map.of("expected_gate_version", gate.get("resource_version"), "artifacts", List.of(answer));
            data(request("POST", "/api/gates/" + gateId + "/submit-input", token,
                    submission, UUID.randomUUID().toString()), 202);
            waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.COMPLETED);
            assertThat(jdbcTemplate.queryForObject("SELECT last_run_status FROM run_schedules WHERE id=?", String.class, schedule))
                    .isEqualTo("completed");
            assertThat(jdbcTemplate.queryForObject("SELECT revision FROM run_read_revisions WHERE run_id=?", Long.class, run))
                    .isPositive();
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                assertThat(hookRequests).hasSize(1);
                assertThat(hookCredentials).containsExactly("worker-test-token");
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM outbound_hook_record WHERE run_id=? AND hook_id=? AND http_status=204",
                        Integer.class, run, webhook.id())).isEqualTo(1);
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification_deliveries WHERE run_id=?", Integer.class, run)).isOne();
                assertThat(jdbcTemplate.queryForMap("""
                        SELECT pause_reason, attempt_count, lease_token IS NULL AS released
                        FROM notification_deliveries WHERE run_id=? AND hook_id=?
                        """, run, brokenWebhook.id())).containsEntry("pause_reason", "SECRET_UNAVAILABLE")
                        .containsEntry("attempt_count", 1).containsEntry("released", true);
            });

            UUID cancelled = launch(token, project.getId(), flow.getCanonicalName());
            waitForRunStatus(cancelled, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
            assertThat(request("POST", "/api/runs/" + cancelled + "/cancel", token, null, null).statusCode()).isEqualTo(202);
            waitForRunStatus(cancelled, Duration.ofSeconds(15), RunStatus.CANCELLED);

            var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, workerId, Instant.now());
            var target = SchedulerTarget.worker(workerId, owner.incarnationId());
            journal.createOrRead(task);
            journal.bindTarget(task.invocationId(), target);
            var delivery = new HttpSchedulerWorkerDelivery(routes, new SchedulerHttpProtocol(schedulerKey), internalPort);
            assertThat(delivery.execute(task, target).httpStatus()).isEqualTo(202);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(journal.find(task.invocationId()).orElseThrow().state()).isEqualTo(SchedulerExecutionState.SUCCEEDED));
        } finally {
            webhookServer.stop(0);
        }
    }

    private void provisionWorkerRole(String password) throws Exception {
        Path grants = Path.of("..", "deploy", "k8s", "worker-postgres.sql");
        String script = Files.readString(grants).replace(":'worker_password'", "'" + password + "'");
        try (var connection = Objects.requireNonNull(jdbcTemplate.getDataSource()).getConnection();
             var statement = connection.createStatement()) {
            statement.execute(script);
            // Verify idempotent tightening of old grants, not just clean provisioning.
            statement.execute("GRANT UPDATE(schedule_leader) ON run_workers TO hgsdlc_worker");
            statement.execute("GRANT UPDATE,DELETE ON worker_metric_samples TO hgsdlc_worker");
            statement.execute(script);
        }
    }

    private static void assertDenied(JdbcTemplate worker, String sql) {
        try {
            worker.execute(sql);
            throw new AssertionError("Worker unexpectedly accepted forbidden SQL: " + sql);
        } catch (DataAccessException failure) {
            assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(PSQLException.class,
                    error -> assertThat(error.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test
    void apiWakesNetworkWorkerForLaunchAndStopWithoutPolling() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), remote);
        setting("runtime.worker.queue-poll-interval", "1h");
        var project = createProject(remote);
        var flow = createPublishedFlow("split-network-wake",
                waitingInputFlow().replace("split-http", "split-network-wake"), "prepare");
        String token = loginOverHttp("admin", "admin");

        try (var worker = startWorker("network-wake-worker", false)) {
            worker.context().getBean("ownedWorkerTimers", ScheduledTaskRegistrar.class).destroy();
            UUID runId = launch(token, project.getId(), flow.getCanonicalName());
            waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
            assertAuthenticationRequired(apiPort, worker, runId);
            var outsider = createTeamUser("wake-outsider", "split-test-password", TeamRole.DEV,
                    createTeam("wake outsider team").getId());
            String outsiderToken = loginOverHttp(outsider.getUsername(), "split-test-password");
            var identity = Map.of("worker_id", worker.identity().workerId(), "incarnation_id", worker.identity().incarnationId());
            assertThat(request(port(worker.context()), "POST", "/internal/worker/runs/" + runId + "/wake",
                    outsiderToken, identity, null).statusCode()).isEqualTo(404);

            assertThat(request("POST", "/api/runs/" + runId + "/cancel", token, null, null).statusCode())
                    .isEqualTo(202);
            waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.CANCELLED);
        }
    }

    @Test
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void workerCompletesAnAcceptedRunAfterControlPlaneStops() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("offline-api-workspace"), remote);
        var project = createProject(remote);
        Path started = tempDir.resolve("command-started");
        Path release = tempDir.resolve("command-release");
        var flow = createPublishedFlow("offline-api", """
                id: offline-api
                version: "1.0"
                canonical_name: offline-api@1.0
                title: Complete after Control Plane stops
                status: published
                start_node_id: command
                failure_node_id: complete
                nodes:
                  - id: command
                    title: Wait for test release
                    type: command
                    instruction: |
                      touch '%s'
                      while [ ! -f '%s' ]; do sleep 0.1; done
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
                """.formatted(started, release), "command");
        String token = loginOverHttp("admin", "admin");
        var database = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword()));
        try (var worker = startWorker("offline-api-worker", false)) {
            UUID runId = launch(token, project.getId(), flow.getCanonicalName());
            try {
                await().atMost(Duration.ofSeconds(15)).until(() -> Files.exists(started));
                assertThat(database.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                        .isEqualTo("RUNNING");
                assertThat(database.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, runId))
                        .isEqualTo(worker.identity().workerId());
                new TestContextManager(getClass()).getTestContext()
                        .markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
                assertThat(apiContext.isActive()).isFalse();
            } finally {
                Files.writeString(release, "continue");
            }
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                    assertThat(database.queryForObject("SELECT status FROM runs WHERE id=?", String.class, runId))
                            .isEqualTo("COMPLETED"));
            assertThat(database.queryForObject("SELECT count(*) FROM node_executions WHERE run_id=? AND node_id='command'",
                    Integer.class, runId)).isEqualTo(1);
        }
    }

    @Test
    void settingsUpdateLeavesTheWorkerCleanupPollAtFixedDelay() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), remote);
        String token = loginOverHttp("admin", "admin");
        String original = data(request("GET", "/api/settings/runtime", token, null, null), 200)
                .path("workspace_cleanup_cron").asText();

        try (var worker = startWorker("cleanup-schedule-worker", false)) {
            worker.context().getBean("ownedWorkerTimers", ScheduledTaskRegistrar.class).destroy();
            var jobs = worker.context().getBean(JobRegistry.class);
            var schedule = jobs.schedules().stream().filter(job -> job.name().equals("workspace-cleanup-queue")).findFirst().orElseThrow().timing();
            assertThat(schedule.intervalMillis()).isEqualTo(120_000L);
            assertThat(schedule.initialDelayMillis()).isZero();
            assertThat(schedule.fixedRate()).isFalse();
            assertThat(schedule.cron()).isNull();

            String updated = "0 30 3 * * *";
            assertThat(request("PUT", "/api/settings/runtime", token,
                    Map.of("workspace_cleanup_cron", updated), null).statusCode()).isEqualTo(200);
            assertThat(jobs.schedules().stream().filter(job -> job.name().equals("workspace-cleanup-queue"))
                    .findFirst().orElseThrow().timing()).isEqualTo(schedule);
        } finally {
            assertThat(request("PUT", "/api/settings/runtime", token,
                    Map.of("workspace_cleanup_cron", original), null).statusCode()).isEqualTo(200);
        }
    }

    @Test
    void purgeWakesTheWorkspaceOwnerAndTheLocalPollRetriesALostSignal() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), remote);
        var project = createProject(remote);
        var flow = createPublishedFlow("split-cleanup", waitingInputFlow().replace("split-http", "split-cleanup"), "prepare");
        String token = loginOverHttp("admin", "admin");

        try (var worker = startWorker("cleanup-worker", false)) {
            var activities = worker.context().getBean(RunActivityRegistry.class);
            var identity = worker.identity();
            var destination = Map.of("worker_id", identity.workerId(), "incarnation_id", identity.incarnationId());
            assertThat(request(port(worker.context()), "POST", WorkerWorkspaceCleanupWakeRequest.PATH,
                    null, destination, null).statusCode()).isEqualTo(401);
            var stale = Map.of("worker_id", identity.workerId(), "incarnation_id", UUID.randomUUID());
            assertThat(request(port(worker.context()), "POST", WorkerWorkspaceCleanupWakeRequest.PATH,
                    token, stale, null).statusCode()).isEqualTo(409);

            var first = cancelledRunWithWorkspace(token, project.getId(), flow.getCanonicalName(), worker);
            try (var existingCleanup = holdCleanup(activities, first)) {
                purgeOldRun(token, first);
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(cleanupError(first)).contains("writers"));
            }

            var second = cancelledRunWithWorkspace(token, project.getId(), flow.getCanonicalName(), worker);
            try (var existingCleanup = holdCleanup(activities, second);
                    var unresponsive = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                jdbcTemplate.update("UPDATE run_workers SET endpoint_uri=? WHERE worker_id=?",
                        "http://127.0.0.1:" + unresponsive.getLocalPort(), identity.workerId());
                routes.refresh();
                purgeOldRun(token, second);
                localCleanupPoll(worker);
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(cleanupError(second)).contains("writers"));
            }
        }
    }

    @Test
    void agePurgeCommitsOnceAcrossTwoApisAndOfflineOwnerCompletesAfterRestart() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-retention-workspace"), remote);
        var project = createProject(remote);
        var flow = createPublishedFlow("split-age-purge",
                waitingInputFlow().replace("split-http", "split-age-purge"), "prepare");
        String token = loginOverHttp("admin", "admin");
        var oldSettings = data(request("GET", "/api/settings/runtime", token, null, null), 200);
        // Keep real recurring scheduling outside the test window; both receivers compete for a persisted invocation.
        String cron = "0 0 0 1 1 *";
        setting("runtime.workspace_cleanup_cron", cron);
        setting("runtime.workspace_retention_days_terminal", "3");
        try (var first = startWorker("retention-first", false)) {
            UUID firstRun = cancelledRunWithWorkspace(token, project.getId(), flow.getCanonicalName(), first);
            Path firstPath = first.root().resolve("runs").resolve(firstRun.toString());
            Files.writeString(Files.createDirectories(firstPath.resolve(".hgsdlc")).resolve("legacy-marker"), "keep until purge");
            assertThat(registry.beginDrain(first.identity())).isTrue();
            routes.refresh();

            try (var second = startWorker("retention-second", false)) {
                UUID secondRun = cancelledRunWithWorkspace(token, project.getId(), flow.getCanonicalName(), second);
                Path secondPath = second.root().resolve("runs").resolve(secondRun.toString());
                Files.writeString(Files.createDirectories(secondPath.resolve(".hgsdlc")).resolve("purge-marker"), "delete");
                // Age only the isolated test Runs, including their latest audit event.
                for (UUID runId : List.of(firstRun, secondRun)) {
                    jdbcTemplate.update("""
                            UPDATE runs SET created_at='2000-01-01',queued_at='2000-01-01',
                                started_at='2000-01-01',finished_at='2000-01-01' WHERE id=?
                            """, runId);
                    jdbcTemplate.update("UPDATE audit_events SET event_time='2000-01-01' WHERE run_id=?", runId);
                }
                jdbcTemplate.update("UPDATE runs SET cleared_at='2000-01-02' WHERE id=?", firstRun);
                UUID firstVolumeId = UUID.fromString(Files.readString(first.root().resolve(".hgsdlc-volume-id")));
                first.close();

                try (var apiA = startApiReplica(true); var apiB = startApiReplica(true)) {
                    var journal = apiA.getBean(SchedulerInvocationJournal.class);
                    var task = SchedulerTaskData.create(SchedulerJobName.RUN_RETENTION_PURGE, null,
                            Instant.parse("2001-01-01T00:00:00Z"), cron);
                    var target = SchedulerTarget.global();
                    journal.createOrRead(task);
                    var a = apiA.getBean(SchedulerInvocationExecutor.class);
                    var b = apiB.getBean(SchedulerInvocationExecutor.class);
                    var barrier = new CyclicBarrier(2);
                    try (var pool = Executors.newFixedThreadPool(2)) {
                        var firstCall = pool.submit(() -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return a.execute(task.invocationId(), target);
                        });
                        var secondCall = pool.submit(() -> {
                            barrier.await(10, TimeUnit.SECONDS);
                            return b.execute(task.invocationId(), target);
                        });
                        firstCall.get(20, TimeUnit.SECONDS);
                        secondCall.get(20, TimeUnit.SECONDS);
                    }
                    var completed = journal.find(task.invocationId()).orElseThrow();
                    assertThat(completed.attemptGeneration()).isOne();
                    assertThat(completed.result()).isEqualTo(
                            SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(2, 0, 0, 0)));
                    assertThat(jdbcTemplate.queryForList(
                            "SELECT id FROM runs WHERE id IN (?,?)", UUID.class, firstRun, secondRun)).isEmpty();
                    assertThat(jdbcTemplate.queryForList(
                            "SELECT run_uuids_json FROM run_purge_audit WHERE scheduler_invocation_id=? AND actor='system'",
                            String.class, task.invocationId())).singleElement().satisfies(json ->
                            assertThat(json).contains(firstRun.toString(), secondRun.toString()));
                    assertThat(firstPath.resolve(".hgsdlc/legacy-marker")).exists();
                    assertThat(jdbcTemplate.queryForObject("""
                            SELECT count(*) FROM workspace_cleanup_jobs WHERE worker_id=? AND target_kind='RUN' AND target_key=?
                            """, Integer.class, first.identity().workerId(), firstRun.toString())).isOne();

                    localCleanupPoll(second);
                    assertWorkerLocalCleanup(secondRun, secondPath, second.root());
                    try (var replacement = startWorker(first.identity().workerId(), first.root(), firstVolumeId, false)) {
                        assertThat(replacement.identity().incarnationId()).isNotEqualTo(first.identity().incarnationId());
                        assertWorkerLocalCleanup(firstRun, firstPath, replacement.root());
                    }
                }
            }
        } finally {
            setting("runtime.workspace_cleanup_cron", oldSettings.path("workspace_cleanup_cron").asText());
            setting("runtime.workspace_retention_days_terminal", oldSettings.path("workspace_retention_days_terminal").asText());
        }
    }

    private void assertWorkerLocalCleanup(UUID runId, Path workspacePath, Path ownerRoot) throws IOException {
        boolean secureOperations;
        try (var directory = Files.newDirectoryStream(ownerRoot)) {
            secureOperations = directory instanceof SecureDirectoryStream<?>;
        }
        await().atMost(Duration.ofSeconds(140)).untilAsserted(() -> {
            var errors = jdbcTemplate.queryForList("""
                    SELECT last_error FROM workspace_cleanup_jobs WHERE target_kind='RUN' AND target_key=?
                    """, String.class, runId.toString());
            if (secureOperations) {
                assertThat(workspacePath).doesNotExist();
                assertThat(errors).isEmpty();
            } else {
                assertThat(workspacePath).exists();
                assertThat(errors).containsExactly("Cleanup could not verify or remove the target (IOException)");
            }
        });
    }

    private RunActivityRegistry.Permit holdCleanup(RunActivityRegistry activities, UUID run) {
        return await().atMost(Duration.ofSeconds(5))
                .until(() -> activities.tryBeginCleanupWithProcessRecovery(run), Objects::nonNull);
    }

    private UUID cancelledRunWithWorkspace(String token, UUID project, String flow, WorkerNode worker) throws Exception {
        UUID run = launch(token, project, flow);
        awaitOwnedWorkspace(worker, run, "cleanup test");
        assertThat(request("POST", "/api/runs/" + run + "/cancel", token, null, null).statusCode()).isEqualTo(202);
        waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.CANCELLED);
        return run;
    }

    private void purgeOldRun(String token, UUID run) throws Exception {
        jdbcTemplate.update("UPDATE runs SET created_at=clock_timestamp()-interval '2 days' WHERE id=?", run);
        var result = request("POST", "/api/runs/purge", token,
                Map.of("delete_before", Instant.now().minus(Duration.ofDays(1)).toString()), null);
        assertThat(data(result, 200).path("candidate_run_count").asInt()).isOne();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE id=?", Integer.class, run)).isZero();
    }

    private String cleanupError(UUID run) {
        return jdbcTemplate.queryForObject("""
                SELECT last_error FROM workspace_cleanup_jobs WHERE target_kind='RUN' AND target_key=?
                """, String.class, run.toString());
    }

    /**
     * Один опрос очереди очистки тем же входом, которым его вызывает таймер: интервал опроса фиксирован
     * (120 с, см. {@code settingsUpdateLeavesTheWorkerCleanupPollAtFixedDelay}), и ждать его в сценарии нечего.
     */
    private static void localCleanupPoll(WorkerNode worker) {
        worker.context().getBean(WorkerWorkspaceCleanupJob.class).scheduled();
    }

    @Test
    void authenticatedApiRoutesToTwoOwnersAndRejectsRevokedAndUnavailableAccess() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        Path apiWorkspace = tempDir.resolve("api-workspace");
        configureRuntime(apiWorkspace, remote);
        setting("runtime.worker.queue-poll-interval", "1h");
        setting("runtime.worker.registry-refresh-interval", "1d");
        var team = createTeam("split worker");
        var firstProject = createProject(remote, team.getId());
        var secondProject = createProject(remote, team.getId());
        var editor = createTeamUser("split-editor", "split-test-password", TeamRole.DEV, team.getId());
        String adminToken = loginOverHttp("admin", "admin");
        String editorToken = loginOverHttp(editor.getUsername(), "split-test-password");
        var flow = createPublishedFlow("split-http", waitingInputFlow(), "prepare");

        try (var first = startWorker("split-worker-0", true)) {
            assertThat(wake(first, UUID.randomUUID(), first.identity()).statusCode()).isEqualTo(409);
            var runA = launch(adminToken, firstProject.getId(), flow.getCanonicalName());
            Path rootA = awaitOwnedWorkspace(first, runA, "first worker only");
            assertTree(adminToken, runA);
            assertThat(file(adminToken, runA).path("content").asText()).isEqualTo("first worker only");
            assertThat(registry.beginDrain(first.identity())).isTrue();
            routes.refresh();
            assertUnsupportedProtocolOnDrainingWorker(first, runA, adminToken);
            clearInvocations(registry);

            setting("runtime.worker.queue-poll-interval", "100ms");
            setting("runtime.events.runs.enabled", "true");
            int schedulerPort;
            try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                schedulerPort = reservation.getLocalPort();
            }
            String schedulerKey = Base64.getEncoder().encodeToString(new byte[32]);
            try (var second = startWorker("split-worker-1", false,
                    "--hgsdlc.scheduler.enabled=true",
                    "--hgsdlc.scheduler.internal-port=" + schedulerPort,
                    "--hgsdlc.scheduler.transport-key=" + schedulerKey,
                    "--runtime.external-gate.public-base-url=http://127.0.0.1:" + apiPort);
                 var replica = startApiReplica()) {
                int replicaPort = port(replica);
                String key = UUID.randomUUID().toString();
                var launch = Map.of("project_id", secondProject.getId(), "flow_canonical_name", flow.getCanonicalName(),
                        "feature_request", "Verify split owner I/O", "ai_session_mode", "isolated_attempt_sessions",
                        "publish_mode", "local");
                UUID runB;
                var simultaneous = new CyclicBarrier(2);
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var left = pool.submit(() -> {
                        simultaneous.await(5, TimeUnit.SECONDS);
                        return data(request(apiPort, "POST", "/api/runs", adminToken, launch, key), 201);
                    });
                    var right = pool.submit(() -> {
                        simultaneous.await(5, TimeUnit.SECONDS);
                        return data(request(replicaPort, "POST", "/api/runs", adminToken, launch, key), 201);
                    });
                    var receipt = left.get(12, TimeUnit.SECONDS);
                    assertThat(right.get(12, TimeUnit.SECONDS)).isEqualTo(receipt);
                    runB = UUID.fromString(receipt.path("run_id").asText());
                }
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE project_id=?",
                        Integer.class, secondProject.getId())).isEqualTo(1);
                Path rootB = awaitOwnedWorkspace(second, runB, "second worker only");
                assertTree(adminToken, runB);
                assertThat(file(adminToken, runB).path("content").asText()).isEqualTo("second worker only");
                long afterMiss = routeReads();
                assertThat(afterMiss).isPositive();
                assertTree(adminToken, runA);
                assertTree(adminToken, runB);
                assertThat(routeReads()).isEqualTo(afterMiss);
                assertThat(Files.exists(first.root().resolve("runs").resolve(runB.toString()))).isFalse();
                assertThat(Files.exists(second.root().resolve("runs").resolve(runA.toString()))).isFalse();
                assertReplicaRun(replicaPort, adminToken, runA, "first worker only");
                assertReplicaRun(replicaPort, adminToken, runB, "second worker only");
                assertAuthenticationRequired(replicaPort, second, runB);
                assertThat(wake(first, runA, new Identity(first.identity().workerId(), UUID.randomUUID())).statusCode())
                        .isEqualTo(409);
                assertThat(wake(first, runB, first.identity()).statusCode()).isEqualTo(409);
                assertThat(wake(first, runA, first.identity()).statusCode()).isEqualTo(202);
                assertLoopbackWakeDoesNotTrustForwardedAddresses(first, runA);

                String hash = file(editorToken, runA).path("hash").asText();
                assertThat(edit(editorToken, runA, "edited by the owner", hash).statusCode()).isEqualTo(200);
                assertThat(Files.readString(rootA.resolve(OWNER_FILE))).isEqualTo("edited by the owner");
                assertThat(Files.readString(rootB.resolve(OWNER_FILE))).isEqualTo("second worker only");

                String beforeLostReply = file(editorToken, runA).path("hash").asText();
                doAnswer(call -> {
                    call.callRealMethod();
                    throw new RunWorkerUnavailableException("Worker reply was lost after the write");
                }).when(ownerHttp).saveFile(eq(runA), eq(OWNER_FILE), eq("written before lost reply"), anyString(), anyString());
                assertThat(edit(editorToken, runA, "written before lost reply", beforeLostReply).statusCode()).isEqualTo(503);
                assertThat(file(replicaPort, editorToken, runA).path("content").asText()).isEqualTo("written before lost reply");
                assertThat(edit(editorToken, runA, "retry with the stale hash", beforeLostReply).statusCode()).isEqualTo(409);

                doAnswer(call -> {
                    // The API already authorized this actor. Revoke edit rights before the real worker request.
                    jdbcTemplate.update("UPDATE users SET team_role = 'PRODUCT_OWNER' WHERE id = ?", editor.getId());
                    return call.callRealMethod();
                }).when(ownerHttp).saveFile(eq(runA), eq(OWNER_FILE), eq("forbidden change"), anyString(), anyString());
                String latest = file(editorToken, runA).path("hash").asText();
                assertThat(edit(editorToken, runA, "forbidden change", latest).statusCode()).isEqualTo(403);
                assertThat(Files.readString(rootA.resolve(OWNER_FILE))).isEqualTo("written before lost reply");

                var journal = new JdbcSchedulerInvocationJournal(jdbcTemplate,
                        new DataSourceTransactionManager(Objects.requireNonNull(jdbcTemplate.getDataSource())),
                        new SchedulerWorkerAdmissionAdapter(registry));
                var target = SchedulerTarget.worker(second.identity().workerId(), second.identity().incarnationId());
                var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, target.workerId(), Instant.now());
                journal.createOrRead(task);
                journal.bindTarget(task.invocationId(), target);
                var protocol = new SchedulerHttpProtocol(schedulerKey);
                var replicaRoutes = replica.getBean(WorkerRouteDirectory.class);
                replicaRoutes.refresh();
                var firstDelivery = new HttpSchedulerWorkerDelivery(routes, protocol, schedulerPort);
                var secondDelivery = new HttpSchedulerWorkerDelivery(replicaRoutes, protocol, schedulerPort);
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var firstCall = pool.submit(() -> firstDelivery.execute(task, target).httpStatus());
                    var secondCall = pool.submit(() -> secondDelivery.execute(task, target).httpStatus());
                    assertThat(List.of(firstCall.get(10, TimeUnit.SECONDS), secondCall.get(10, TimeUnit.SECONDS)))
                            .allSatisfy(code -> assertThat(code).isIn(200, 202));
                }
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                    var completed = journal.find(task.invocationId()).orElseThrow();
                    assertThat(completed.state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
                    assertThat(completed.attemptGeneration()).isEqualTo(1);
                });
                var reviewer = createTeamUser("split-reviewer", "split-test-password", TeamRole.QA, team.getId());
                var outsider = createTeamUser("split-review-outsider", "split-test-password", TeamRole.QA,
                        createTeam("split review outsiders").getId());
                String reviewerToken = loginOverHttp(reviewer.getUsername(), "split-test-password");
                String outsiderToken = loginOverHttp(outsider.getUsername(), "split-test-password");
                UUID callbackRun = assertClusterCallbackAndSse(replica, adminToken, reviewerToken,
                        outsiderToken, createProject(remote, team.getId()).getId(), second);
                assertRunEventsRevoked(replicaPort, reviewerToken, reviewer.getId(), outsider.getTeamId(), callbackRun);

                first.close();
                var unavailable = request("GET", filePath(runA), adminToken, null, null);
                assertThat(unavailable.statusCode()).isEqualTo(503);
                assertThat(request(replicaPort, "GET", filePath(runA), adminToken, null, null).statusCode()).isEqualTo(503);
                assertThat(audit(replicaPort, adminToken, runA)).isEqualTo(audit(apiPort, adminToken, runA));
                assertThat(file(adminToken, runB).path("content").asText()).isEqualTo("second worker only");
                assertThat(file(replicaPort, adminToken, runB).path("content").asText()).isEqualTo("second worker only");
                assertThat(Files.exists(apiWorkspace.resolve("runs").resolve(runA.toString()))).isFalse();
                assertThat(Files.exists(apiWorkspace.resolve("runs").resolve(runB.toString()))).isFalse();
                UUID volumeId = UUID.fromString(Files.readString(first.root().resolve(".hgsdlc-volume-id")));
                replica.close();
                try (var replacement = startWorker(first.identity().workerId(), first.root(), volumeId, true);
                     var replacementApi = startApiReplica()) {
                    assertThat(replacement.identity().incarnationId()).isNotEqualTo(first.identity().incarnationId());
                    assertThat(wake(replacement, runA, first.identity()).statusCode()).isEqualTo(409);
                    routes.refresh();
                    int replacementPort = port(replacementApi);
                    assertThat(file(adminToken, runA).path("content").asText()).isEqualTo("written before lost reply");
                    assertThat(file(replacementPort, adminToken, runA).path("content").asText())
                            .isEqualTo("written before lost reply");
                    assertThat(file(replacementPort, adminToken, runB).path("content").asText())
                            .isEqualTo("second worker only");
                    assertThat(data(request(replacementPort, "POST", "/api/runs", adminToken, launch, key), 201)
                            .path("run_id").asText()).isEqualTo(runB.toString());
                    assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE project_id=?",
                            Integer.class, secondProject.getId())).isEqualTo(1);
                    assertRunSnapshot(replacementPort, adminToken, callbackRun, RunStatus.COMPLETED);
                    var observedPrs = assertPartialPrObservation(replacementPort, adminToken, runB,
                            secondProject.getScmProviderId(), second, journal, target, firstDelivery);
                    second.close();
                    assertThat(prStates(replacementPort, adminToken, runB)).isEqualTo(observedPrs);
                    assertThat(prStates(apiPort, adminToken, runB)).isEqualTo(observedPrs);
                    assertThat(request(replacementPort, "GET", "/api/runs/" + runB + "/pr-states",
                            outsiderToken, null, null).statusCode()).isEqualTo(404);
                    assertCallbackRunReads(replacementPort, adminToken, callbackRun);
                    assertCallbackRunReads(apiPort, adminToken, callbackRun);
                }
            }
        }
    }

    @Test
    void visualCommentUsesRealOwnerAndRejectsStaleOrForeignWorker() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        Path apiWorkspace = tempDir.resolve("visual-api-workspace");
        configureRuntime(apiWorkspace, remote);
        setting("runtime.worker.queue-poll-interval", "1h");
        var team = createTeam("split visual team");
        var project = createProject(remote, team.getId());
        var owner = createTeamUser("split-visual-po", "split-test-password", TeamRole.PRODUCT_OWNER, team.getId());
        var outsider = createTeamUser("split-visual-outsider", "split-test-password", TeamRole.PRODUCT_OWNER,
                createTeam("split visual outsider team").getId());
        String adminToken = loginOverHttp("admin", "admin");
        String ownerToken = loginOverHttp(owner.getUsername(), "split-test-password");
        String outsiderToken = loginOverHttp(outsider.getUsername(), "split-test-password");
        var flow = createPublishedFlow("split-visual", """
                id: split-visual
                version: "1.0"
                canonical_name: split-visual@1.0
                title: Split visual review
                start_node_id: design
                failure_node_id: done
                nodes:
                  - id: design
                    title: Build visual source
                    type: command
                    instruction: |
                      set -eu
                      current=$(ls -dt .hgsdlc/nodes/design/attempt-* | head -n 1)
                      mkdir -p "$current/review"
                      printf '%s\\n' '<h1 data-design-id="title">Review me</h1>' > "$current/review/screen.html"
                    execution_context: []
                    produced_artifacts:
                      - {scope: run, path: review/screen.html, required: true}
                    expected_mutations: []
                    on_success: {transition: review}
                  - id: review
                    title: Visual Review
                    type: human_approval
                    instruction: Review visual source
                    assignee: PRODUCT_OWNER
                    execution_context:
                      - {type: artifact_ref, node_id: design, path: review/screen.html, scope: run,
                         required: true, transfer_mode: by_ref}
                    on_approve: {transition: done}
                    on_rework: {transition: design}
                  - id: done
                    title: Complete
                    type: terminal
                    execution_context: []
                """, "design");

        String commentsPath;
        Map<String, Object> selection;
        UUID runId;
        try (var worker = startWorker("split-visual-owner", true)) {
            runId = launch(adminToken, project.getId(), flow.getCanonicalName());
            var waiting = waitForRunStatus(runId, Duration.ofSeconds(30), RunStatus.WAITING_GATE);
            var gate = waitForGateStatus(runId, Duration.ofSeconds(15),
                    ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_ASSIGNEE_DECISION);
            Path root = worker.root().resolve("runs").resolve(runId.toString());
            assertThat(Path.of(waiting.getWorkspaceRoot())).isEqualTo(root);
            String path = ".hgsdlc/nodes/design/attempt-1/review/screen.html";
            Path screen = root.resolve(path);
            byte[] original = Files.readAllBytes(screen);
            assertThat(new String(original, StandardCharsets.UTF_8)).isEqualTo("<h1 data-design-id=\"title\">Review me</h1>\n");
            assertThat(Files.exists(apiWorkspace.resolve("runs").resolve(runId.toString()))).isFalse();

            String diffPath = "/api/gates/" + gate.getId() + "/diff?path=" + path;
            var diff = data(request("GET", diffPath, ownerToken, null, null), 200);
            assertThat(diff.path("modified_content").asText()).isEqualTo(new String(original, StandardCharsets.UTF_8));
            String normalizedSha = diff.path("artifact_context").path("content_sha256").asText();
            String sha = ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(original);
            Map<String, Object> artifact = Map.of("workspace_path", path, "content_sha256", normalizedSha);
            Map<String, Object> visual = Map.of("file_sha256", sha, "element_id", "title",
                    "point", Map.of("x", 0.5, "y", 0.5), "viewport", Map.of("width", 1440, "height", 900), "quote", "Review me");
            commentsPath = "/api/runtime/gates/" + gate.getId() + "/review-comments";
            selection = Map.of("visual_context", visual, "artifact_context", artifact);
            String signature = data(request("POST", commentsPath + "/context", ownerToken, selection, null), 200)
                    .path("context_signature").asText();
            assertThat(signature).matches("[0-9a-f]{64}");
            assertThat(request("POST", commentsPath + "/context", outsiderToken, selection, null).statusCode()).isIn(403, 404);
            String message = UUID.randomUUID().toString();
            Map<String, Object> comment = Map.of("visual_context", visual, "artifact_context", artifact,
                    "context_signature", signature, "body", "A split-worker visual comment", "client_request_id", message);
            Files.writeString(screen, "<h1 data-design-id=\"title\">Changed</h1>");
            assertThat(request("POST", commentsPath, ownerToken, comment, message).statusCode()).isEqualTo(409);
            Files.write(screen, original);
            var saved = data(request("POST", commentsPath, ownerToken, comment, message), 200);
            assertThat(saved.path("context_type").asText()).isEqualTo("VISUAL");
            assertThat(saved.path("visual_context").path("element_id").asText()).isEqualTo("title");
            Files.delete(screen);
            assertThat(data(request("POST", commentsPath, ownerToken, comment, message), 200)).isEqualTo(saved);
            assertThat(data(request("GET", commentsPath, ownerToken, null, null), 200).size()).isEqualTo(1);

            String privateRoot = "/internal/worker/runs/" + runId;
            Map<String, Object> internal = Map.of("visualContext", visual, "artifactContext",
                    Map.of("workspacePath", path, "contentSha256", normalizedSha));
            var staleProof = request(port(worker.context()), "POST", privateRoot + "/confirm-gate-context", ownerToken,
                    Map.of("worker_id", worker.identity().workerId(), "incarnation_id", UUID.randomUUID(),
                            "gate_id", gate.getId(), "selection", internal), null);
            assertThat(staleProof.statusCode()).isEqualTo(503);
            assertThat(staleProof.headers().firstValue("X-HGSDLC-Worker-Route")).contains("stale");
            try (var other = startWorker("split-visual-other", false)) {
                var foreignProof = request(port(other.context()), "POST", privateRoot + "/confirm-gate-context", ownerToken,
                        Map.of("worker_id", other.identity().workerId(), "incarnation_id", other.identity().incarnationId(),
                                "gate_id", gate.getId(), "selection", internal), null);
                assertThat(foreignProof.statusCode()).isEqualTo(503);
                assertThat(Files.exists(other.root().resolve("runs").resolve(runId.toString()))).isFalse();
            }
        }
        assertThat(request("POST", commentsPath + "/context", ownerToken, selection, null).statusCode()).isEqualTo(503);
        assertThat(data(request("GET", commentsPath, ownerToken, null, null), 200).size()).isEqualTo(1);
    }

    @Test
    void workspaceReadsAndWritesTheSameRunThroughSplitAndStandalone() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), remote);
        var team = createTeam("tree routing team");
        var project = createProject(remote, team.getId());
        var flow = createPublishedFlow("split-tree", waitingInputFlow().replace("split-http", "split-tree"), "prepare");
        String token = loginOverHttp("admin", "admin");
        String workerId = "tree-worker";
        UUID priorIncarnation;
        Path root;
        UUID runId;
        JsonNode splitTree;
        JsonNode updatedTree;

        try (var worker = startWorker(workerId, true)) {
            priorIncarnation = worker.identity().incarnationId();
            runId = launch(token, project.getId(), flow.getCanonicalName());
            awaitOwnedWorkspace(worker, runId, "file on the owner's volume");
            root = worker.root();
            splitTree = tree(apiPort, token, runId);
            assertThat(splitTree.path("workspace_ready").asBoolean()).isTrue();
            assertThat(splitTree.path("nodes"))
                    .anySatisfy(node -> assertThat(node.path("path").asText()).isEqualTo(OWNER_FILE));
            assertThat(request("GET", "/api/runs/" + runId + "/tree?path=missing-repo", token, null, null).statusCode())
                    .isEqualTo(404);
        }

        assertThat(request("GET", treePath(runId), token, null, null).statusCode()).isEqualTo(503);
        var outsider = createTeamUser("tree-outsider", "split-test-password", TeamRole.DEV,
                createTeam("tree outsider team").getId());
        String outsiderToken = loginOverHttp(outsider.getUsername(), "split-test-password");
        var editor = createTeamUser("workspace-editor", "split-test-password", TeamRole.DEV, team.getId());
        String editorToken = loginOverHttp(editor.getUsername(), "split-test-password");
        String updatedContent = "edited through the isolated workspace API";
        UUID volumeId = UUID.fromString(Files.readString(root.resolve(".hgsdlc-volume-id")));
        try (var worker = startWorkspaceProcess("worker", workerId, root, volumeId);
                var api = startWorkspaceProcess("api", workerId, root, volumeId)) {
            assertThat(tree(api.port(), token, runId)).isEqualTo(splitTree);
            assertThat(request(api.port(), "GET", treePath(runId), outsiderToken, null, null).statusCode()).isEqualTo(404);

            var stale = request(worker.port(), "POST", "/internal/worker/runs/" + runId + "/tree", token,
                    Map.of("worker_id", workerId, "incarnation_id", priorIncarnation, "path", "main"), null);
            assertThat(stale.statusCode()).isEqualTo(503);
            assertThat(stale.headers().firstValue("X-HGSDLC-Worker-Route")).contains("stale");

            String baseHash = file(api.port(), editorToken, runId).path("hash").asText();
            String updatedHash = data(edit(api.port(), editorToken, runId, updatedContent, baseHash), 200)
                    .path("hash").asText();
            assertThat(updatedHash).isNotBlank().isNotEqualTo(baseHash);
            var updatedFile = file(api.port(), editorToken, runId);
            assertThat(updatedFile.path("content").asText()).isEqualTo(updatedContent);
            assertThat(updatedFile.path("hash").asText()).isEqualTo(updatedHash);

            assertThat(edit(api.port(), editorToken, runId, "stale hash", baseHash).statusCode()).isEqualTo(409);
            assertThat(edit(api.port(), outsiderToken, runId, "cross-team edit", updatedHash).statusCode())
                    .isEqualTo(404);
            var staleWrite = request(worker.port(), "POST", "/internal/worker/runs/" + runId + "/save-file", editorToken,
                    Map.of("worker_id", workerId, "incarnation_id", priorIncarnation, "path", OWNER_FILE,
                            "content", "stale worker", "base_hash", updatedHash), null);
            assertThat(staleWrite.statusCode()).isEqualTo(503);
            assertThat(staleWrite.headers().firstValue("X-HGSDLC-Worker-Route")).contains("stale");
            assertThat(file(api.port(), editorToken, runId)).isEqualTo(updatedFile);
            updatedTree = tree(api.port(), token, runId);

            worker.close();
            assertThat(request(api.port(), "GET", treePath(runId), token, null, null).statusCode()).isEqualTo(503);
            assertThat(edit(api.port(), editorToken, runId, "owner offline", updatedHash).statusCode()).isEqualTo(503);
        }
        try (var standalone = startLocalOwner(workerId, root, volumeId, true, "standalone")) {
            int standalonePort = port(standalone.context());
            assertThat(tree(standalonePort, token, runId)).isEqualTo(updatedTree);
            assertThat(file(standalonePort, editorToken, runId).path("content").asText()).isEqualTo(updatedContent);
        }
    }

    @Test
    void launchesWithAnAttachmentAndReadsOwnerDataOnSeparateClasspaths() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        Path apiWorkspace = tempDir.resolve("api-workspace");
        configureRuntime(apiWorkspace, remote);
        var team = createTeam("run data routing team");
        var project = createProject(remote, team.getId());
        var flow = createPublishedFlow("split-run-data",
                waitingInputFlow().replace("split-http", "split-run-data"), "prepare");
        String token = loginOverHttp("admin", "admin");
        var outsider = createTeamUser("run-data-outsider", "split-test-password", TeamRole.DEV,
                createTeam("run data outsider team").getId());
        String outsiderToken = loginOverHttp(outsider.getUsername(), "split-test-password");

        String workerId = "run-data-worker";
        Path workspace = Files.createDirectory(tempDir.resolve(workerId)).toRealPath();
        UUID volumeId = UUID.randomUUID();
        Files.writeString(workspace.resolve(".hgsdlc-volume-id"), volumeId.toString());
        String attachment = "Instructions for this Run\n";
        UUID runId;
        UUID artifactId;
        String logPath;
        String artifactPath;
        String gateChangesPath;
        String gateDiffPath;
        String prStatesPath;
        JsonNode log;
        JsonNode artifact;
        JsonNode gateChanges;
        JsonNode gateDiff;
        JsonNode prStates;

        try (var worker = startWorkspaceProcess("launch-worker", workerId, workspace, volumeId)) {
            var launch = request("POST", "/api/runs", token, Map.of(
                    "project_id", project.getId(), "flow_canonical_name", flow.getCanonicalName(),
                    "feature_request", "Verify attachment materialization and owner reads",
                    "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local",
                    "user_files", List.of(Map.of("name", "instructions.txt", "content_base64",
                            Base64.getEncoder().encodeToString(attachment.getBytes(StandardCharsets.UTF_8))))),
                    UUID.randomUUID().toString());
            runId = UUID.fromString(data(launch, 201).path("run_id").asText());
            var ready = waitForRunStatus(runId, Duration.ofSeconds(25), RunStatus.WAITING_GATE);
            Path runRoot = Path.of(ready.getWorkspaceRoot());
            assertThat(runRoot).isEqualTo(workspace.resolve("runs").resolve(runId.toString()));
            assertThat(Files.readString(runRoot.resolve(".hgsdlc/user_ctx/instructions.txt"))).isEqualTo(attachment);
            assertThat(Files.exists(apiWorkspace.resolve("runs").resolve(runId.toString()))).isFalse();
            var executionId = jdbcTemplate.queryForObject("""
                    SELECT id FROM node_executions WHERE run_id = ? AND node_id = 'prepare'
                    """, UUID.class, runId);
            artifactId = jdbcTemplate.queryForObject("""
                    SELECT id FROM artifact_versions WHERE run_id = ? AND node_id = 'prepare'
                    """, UUID.class, runId);
            logPath = "/api/runs/" + runId + "/nodes/" + executionId + "/log";
            artifactPath = "/api/runs/" + runId + "/artifacts/" + artifactId + "/content";
            log = data(request("GET", logPath + "?offset=0&source=stdout", token, null, null), 200);
            assertThat(log.path("content").asText()).contains("draft answer");
            assertThat(log.path("running").asBoolean()).isFalse();
            artifact = data(request("GET", artifactPath, token, null, null), 200);
            assertThat(artifact.path("content").asText()).contains("draft answer");

            Files.writeString(runRoot.resolve("main/README.md"), "# Change at the Run owner\n");
            UUID gateId = (UUID) gateSnapshot(runId).get("id");
            gateChangesPath = "/api/gates/" + gateId + "/changes";
            gateDiffPath = "/api/gates/" + gateId + "/diff?path=main/README.md";
            prStatesPath = "/api/runs/" + runId + "/pr-states";
            gateChanges = data(request("GET", gateChangesPath, token, null, null), 200);
            assertThat(gateChanges.path("git_changes")).isNotEmpty();
            gateDiff = data(request("GET", gateDiffPath, token, null, null), 200);
            assertThat(gateDiff.path("modified_content").asText()).contains("# Change at the Run owner");
            prStates = data(request("GET", prStatesPath, token, null, null), 200);
            assertThat(prStates.isArray()).isTrue();
        }

        try (var worker = startWorkspaceProcess("worker", workerId, workspace, volumeId);
                var api = startWorkspaceProcess("api", workerId, workspace, volumeId)) {
            assertThat(data(request(api.port(), "GET", logPath + "?offset=0&source=stdout", token, null, null), 200))
                    .isEqualTo(log);
            String nextChunk = logPath + "?source=stdout&offset=" + log.path("offset").asLong();
            var finishedLog = data(request(api.port(), "GET", nextChunk, token, null, null), 200);
            assertThat(finishedLog.path("content").asText()).isEmpty();
            assertThat(finishedLog.path("offset")).isEqualTo(log.path("offset"));
            assertThat(data(request(api.port(), "GET", artifactPath, token, null, null), 200)).isEqualTo(artifact);
            assertThat(data(request(api.port(), "GET", gateChangesPath, token, null, null), 200)).isEqualTo(gateChanges);
            assertThat(data(request(api.port(), "GET", gateDiffPath, token, null, null), 200)).isEqualTo(gateDiff);
            assertThat(data(request(api.port(), "GET", prStatesPath, token, null, null), 200)).isEqualTo(prStates);
            assertThat(request(api.port(), "GET", artifactPath, outsiderToken, null, null).statusCode()).isEqualTo(404);
            var identity = registry.findByWorkerId(workerId).orElseThrow().registration().identity();
            String internalArtifactPath = "/internal/worker/runs/" + runId + "/artifact";
            assertThat(request(worker.port(), "POST", internalArtifactPath, outsiderToken,
                    Map.of("worker_id", workerId, "incarnation_id", identity.incarnationId(), "item_id", artifactId),
                    null).statusCode()).isEqualTo(404);

            worker.close();
            assertThat(request(api.port(), "GET", logPath, token, null, null).statusCode()).isEqualTo(503);
            assertThat(request(api.port(), "GET", artifactPath, token, null, null).statusCode()).isEqualTo(503);
        }
    }

    @Test
    void operatorShutdownRetiresOnlySelectedWorkerAndRoutesNewRunsToTheOther() throws Exception {
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), remote);
        setting("runtime.worker.queue-poll-interval", "100ms");
        var firstProject = createProject(remote);
        var secondProject = createProject(remote);
        var flow = createPublishedFlow("split-shutdown", waitingInputFlow().replace("split-http", "split-shutdown"),
                "prepare");
        String token = loginOverHttp("admin", "admin");
        String workersPath = "/api/runtime/server-state/workers";

        try (var first = startWorker("shutdown-first", true)) {
            var runA = launch(token, firstProject.getId(), flow.getCanonicalName());
            awaitOwnedWorkspace(first, runA, "first worker only");

            try (var second = startWorker("shutdown-second", true)) {
                var target = first.identity();
                assertThat(request("POST", workersPath + "/shutdown", token, Map.of(
                        "worker_id", target.workerId(), "incarnation_id", target.incarnationId()), null).statusCode())
                        .isEqualTo(202);

                var runB = launch(token, secondProject.getId(), flow.getCanonicalName());
                awaitOwnedWorkspace(second, runB, "second worker only");
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                    var directory = data(request("GET", workersPath, token, null, null), 200);
                    assertThat(directory.path("workers")).anySatisfy(worker -> {
                        assertThat(worker.path("worker_id").asText()).isEqualTo(target.workerId());
                        assertThat(worker.path("shutdown_state").asText()).isEqualTo("STOPPED");
                    });
                });
                var retiredRun = data(request("GET", "/api/runs/" + runA, token, null, null), 200);
                assertThat(retiredRun.path("status").asText()).isEqualTo("cancelled");
                assertThat(retiredRun.path("error_code").asText()).isEqualTo("WORKER_OPERATOR_SHUTDOWN");
                assertThat(publicRunStatus(apiPort, token, runB)).isEqualTo("waiting_gate");
            }
        }
    }

    @Test
    void apiAndWorkerReplacementPreserveCreatedRunAndOpenGate() throws Exception {
        String name = "recovery-worker";
        String remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("api-workspace"), remote);
        setting("runtime.worker.queue-poll-interval", "1h");
        setting("runtime.worker.registry-refresh-interval", "1d");
        var team = createTeam("recovery team");
        var waitingProject = createProject(remote, team.getId());
        var createdProject = createProject(remote, team.getId());
        var flow = createPublishedFlow("split-recovery", waitingInputFlow().replace("split-http", "split-recovery"), "prepare");
        String token = loginOverHttp("admin", "admin");
        Map<String, Object> input = Map.of("project_id", createdProject.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Preserve committed creation",
                "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local");
        String key = UUID.randomUUID().toString();
        JsonNode receipt;
        UUID createdRun;
        UUID waitingRun;
        Map<String, Object> originalGate;
        Path originalWorkspace;
        Path root;
        Identity originalWorker;

        try (var first = startWorker(name, false); var originalApi = startApiReplica()) {
            root = first.root();
            originalWorker = first.identity();
            first.context().getBean("ownedWorkerTimers", ScheduledTaskRegistrar.class).destroy();
            var dispatcher = first.context().getBean(OwnedRunDispatcher.class);
            waitingRun = launch(token, waitingProject.getId(), flow.getCanonicalName());
            dispatcher.wake(waitingRun);
            originalWorkspace = awaitOwnedWorkspace(first, waitingRun, "preserved on owner's volume");
            originalGate = gateSnapshot(waitingRun);

            jdbcTemplate.update("UPDATE run_workers SET endpoint_uri = ? WHERE worker_id = ?", "http://127.0.0.1:0", name);
            originalApi.getBean(WorkerRouteDirectory.class).refresh();
            try {
                receipt = data(request(port(originalApi), "POST", "/api/runs", token, input, key), 201);
            } finally {
                jdbcTemplate.update("UPDATE run_workers SET endpoint_uri = ? WHERE worker_id = ?",
                        "http://127.0.0.1:" + port(first.context()), name);
            }
            createdRun = UUID.fromString(receipt.path("run_id").asText());
            assertThat(receipt.path("status").asText()).isEqualTo("created");
            assertThat(runRepository.findById(createdRun).orElseThrow().getStatus()).isEqualTo(RunStatus.CREATED);
            originalApi.close();

            try (var replacementApi = startApiReplica()) {
                int api = port(replacementApi);
                assertThat(data(request(api, "POST", "/api/runs", token, input, key), 201)).isEqualTo(receipt);
                assertThat(publicRunStatus(api, token, createdRun)).isEqualTo("created");
                assertThat(publicRunStatus(api, token, waitingRun)).isEqualTo("waiting_gate");
                assertThat(file(api, token, waitingRun).path("content").asText()).isEqualTo("preserved on owner's volume");
                assertThat(registry.findByWorkerId(name).orElseThrow().registration().identity()).isEqualTo(originalWorker);

                first.close();
                assertThat(publicRunStatus(api, token, createdRun)).isEqualTo("created");
                assertThat(publicRunStatus(api, token, waitingRun)).isEqualTo("waiting_gate");
                assertThat(request(api, "GET", filePath(waitingRun), token, null, null).statusCode()).isEqualTo(503);

                UUID volumeId = UUID.fromString(Files.readString(root.resolve(".hgsdlc-volume-id")));
                try (var replacement = startWorker(name, root, volumeId, true)) {
                    assertThat(replacement.identity().workerId()).isEqualTo(originalWorker.workerId());
                    assertThat(replacement.identity().incarnationId()).isNotEqualTo(originalWorker.incarnationId());
                    assertThat(replacement.root()).isEqualTo(root);
                    assertThat(wake(replacement, createdRun, originalWorker).statusCode()).isEqualTo(409);
                    assertThat(wake(replacement, createdRun, replacement.identity()).statusCode()).isEqualTo(202);
                    var advanced = waitForRunStatus(createdRun, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
                    assertThat(Path.of(advanced.getWorkspaceRoot())).isEqualTo(root.resolve("runs").resolve(createdRun.toString()));

                    assertThat(data(request(api, "POST", "/api/runs", token, input, key), 201)).isEqualTo(receipt);
                    assertThat(gateSnapshot(waitingRun)).isEqualTo(originalGate);
                    assertThat(publicRunStatus(api, token, waitingRun)).isEqualTo("waiting_gate");
                    assertThat(request(api, "GET", filePath(waitingRun), token, null, null).statusCode()).isEqualTo(503);
                    assertThat(file(api, token, waitingRun).path("content").asText()).isEqualTo("preserved on owner's volume");
                    assertThat(Files.readString(originalWorkspace.resolve(OWNER_FILE))).isEqualTo("preserved on owner's volume");
                    assertThat(jdbcTemplate.queryForList(
                            "SELECT worker_id FROM runs WHERE id IN (?, ?)", String.class, waitingRun, createdRun))
                            .containsExactly(name, name);
                    assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE feature_request = ?",
                            Integer.class, input.get("feature_request"))).isEqualTo(1);

                    UUID gateId = (UUID) originalGate.get("id");
                    JsonNode inputArtifact = objectMapper.readTree(originalGate.get("payload_json").toString())
                            .path("human_input_artifacts").get(0);
                    var answer = Map.of("artifact_key", inputArtifact.path("artifact_key").asText(),
                            "path", inputArtifact.path("path").asText(), "scope", inputArtifact.path("scope").asText(),
                            "content_base64", "cmVjb3ZlcmVkIGFuc3dlcg==");
                    var submission = Map.of("expected_gate_version", originalGate.get("resource_version"), "artifacts",
                            List.of(answer));
                    var submitted = request(api, "POST", "/api/gates/" + gateId + "/submit-input", token,
                            submission, UUID.randomUUID().toString());
                    data(submitted, 202);
                    assertThat(wake(replacement, waitingRun, replacement.identity()).statusCode()).isEqualTo(202);
                    waitForRunStatus(waitingRun, Duration.ofSeconds(15), RunStatus.COMPLETED);
                }
            }
        }
    }

    private Map<String, Object> gateSnapshot(UUID runId) {
        return jdbcTemplate.queryForMap("""
                SELECT id, status, node_execution_id, resource_version, payload_json
                FROM gate_instances WHERE run_id = ?
                """, runId);
    }

    private String publicRunStatus(int api, String token, UUID id) throws Exception {
        return data(request(api, "GET", "/api/runs/" + id, token, null, null), 200).path("status").asText();
    }

    private ConfigurableApplicationContext startApiReplica() {
        return startApiReplica(false);
    }

    private ConfigurableApplicationContext startApiReplica(boolean retentionScheduler) {
        var application = StandaloneTestEnvironment.application(ApiApplication.class);
        var args = new ArrayList<>(List.of("--server.address=127.0.0.1", "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                "--hgsdlc.application.role=api",
                "--hgsdlc.worker.execution-profile-key=split-http"));
        if (retentionScheduler) {
            application.sources(TestSchedulerJobSelectionConfiguration.class);
            args.add("--hgsdlc.scheduler.enabled=true");
            args.add("--test.scheduler.jobs=run-retention-purge");
        }
        return application.run(args.toArray(String[]::new));
    }

    private void assertReplicaRun(int replicaPort, String token, UUID runId, String content) throws Exception {
        var history = audit(replicaPort, token, runId);
        assertThat(history).anySatisfy(entry -> assertThat(entry.path("event_type").asText())
                .isEqualTo("node_execution_succeeded"));
        assertThat(history).isEqualTo(audit(apiPort, token, runId));
        assertTree(replicaPort, token, runId);
        assertThat(file(replicaPort, token, runId).path("content").asText()).isEqualTo(content);
    }

    private UUID assertClusterCallbackAndSse(ConfigurableApplicationContext replica, String token, String reviewerToken,
                                              String outsiderToken, UUID project, WorkerNode owner) throws Exception {
        int replicaPort = port(replica);
        var provider = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        var posts = new AtomicInteger();
        var hookRequested = new CountDownLatch(1);
        var releaseHook = new CountDownLatch(1);
        provider.createContext("/job/e2e/job/gate-job/buildWithParameters", exchange -> {
            posts.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Location",
                    "http://127.0.0.1:" + provider.getAddress().getPort() + "/queue/item/1/");
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });
        provider.createContext("/notify-completed", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                hookRequested.countDown();
                if (!releaseHook.await(15, TimeUnit.SECONDS)) {
                    exchange.sendResponseHeaders(500, -1);
                    return;
                }
                exchange.sendResponseHeaders(204, -1);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        provider.start();
        var properties = apiContext.getBean(ExternalGateProperties.class);
        String oldBaseUrl = properties.getPublicBaseUrl();
        properties.setPublicBaseUrl("http://127.0.0.1:" + apiPort);
        try {
            webhooks.updateSettings(project, true);
            webhooks.createOutbound(project, "completion", "Completion",
                    "http://127.0.0.1:" + provider.getAddress().getPort() + "/notify-completed",
                    "POST", "RUN_COMPLETED", null, null);
            var adapter = data(request("POST", "/api/projects/" + project + "/external-gates/adapters", token, Map.of(
                    "providerType", "jenkins", "displayName", "Cluster callback", "secretInput", "test-token",
                    "activate", true, "completion_mode", "CALLBACK", "completion_timeout_seconds", 300,
                    "configYaml", """
                            connection:
                              baseUrl: http://127.0.0.1:%d
                              username: svc
                              crumb: off
                            job:
                              path: e2e/gate-job
                            request:
                              parameters:
                                - {name: RETURN_URL, value: '${gate.callback_url}', in: body}
                            """.formatted(provider.getAddress().getPort())), null), 201);
            var flow = createPublishedFlow("split-callback", """
                    id: split-callback
                    version: "1.0"
                    canonical_name: split-callback@1.0
                    title: Cluster callback
                    status: published
                    start_node_id: prepare
                    failure_node_id: complete
                    nodes:
                      - id: prepare
                        title: Prepare
                        type: command
                        instruction: printf 'cluster callback'
                        execution_context: []
                        produced_artifacts: []
                        expected_mutations: []
                        on_success: {transition: approval}
                      - id: approval
                        title: Approval
                        type: human_approval
                        assignee: TEAM_MEMBER
                        reviewers: [QA]
                        execution_context: []
                        produced_artifacts: []
                        expected_mutations: []
                        on_approve: {transition: gate}
                        on_rework: {transition: prepare}
                      - id: gate
                        title: External Gate
                        type: external_gate
                        execution_context: []
                        adapter: {type: jenkins}
                        on_success: {transition: complete}
                        on_rework: {transition: prepare, max_loop_count: 1, keep_changes: true, session_policy: resume_previous_session}
                        on_timeout: {transition: complete}
                      - id: complete
                        title: Complete
                        type: terminal
                        execution_context: []
                        produced_artifacts: []
                        expected_mutations: []
                    """, "prepare");
            var launched = data(request(replicaPort, "POST", "/api/runs", token, Map.of(
                    "project_id", project, "flow_canonical_name", flow.getCanonicalName(),
                    "feature_request", "Cluster callback", "publish_mode", "local",
                    "ai_session_mode", "isolated_attempt_sessions",
                    "external_gate_bindings", Map.of("gate", adapter.path("id").asText())),
                    UUID.randomUUID().toString()), 201);
            UUID run = UUID.fromString(launched.path("run_id").asText());
            waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
            UUID approval = jdbcTemplate.queryForObject("SELECT id FROM gate_instances WHERE run_id=?", UUID.class, run);
            assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id=?", String.class, run))
                    .isEqualTo(owner.identity().workerId());
            assertHiddenRunSnapshot(apiPort, outsiderToken, run);
            assertHiddenRunSnapshot(replicaPort, outsiderToken, run);

            var first = openRunEvents(apiPort, token, run);
            var second = openRunEvents(replicaPort, token, run);
            try (var firstStream = new BufferedReader(new InputStreamReader(first.getInputStream(), StandardCharsets.UTF_8));
                 var secondStream = new BufferedReader(new InputStreamReader(second.getInputStream(), StandardCharsets.UTF_8))) {
                var left = assertRunSnapshot(firstStream, run, RunStatus.WAITING_GATE);
                var right = assertRunSnapshot(secondStream, run, RunStatus.WAITING_GATE);
                assertThat(sectionRevisions(left)).isEqualTo(sectionRevisions(right));
                String gatePath = "/api/runtime/gates/" + approval;
                long version = jdbcTemplate.queryForObject(
                        "SELECT resource_version FROM gate_instances WHERE id=?", Long.class, approval);
                var review = data(request(replicaPort, "POST", gatePath + "/start-review", token, Map.of(
                        "expected_gate_version", version, "initial_verdict", "APPROVE",
                        "comment", "initial review", "client_request_id", UUID.randomUUID()), null), 200);
                assertThat(review.path("phase").asText()).isEqualTo("REVIEW_IN_PROGRESS");
                left = assertSectionUpdate(firstStream, run, left, "gate");
                right = assertSectionUpdate(secondStream, run, right, "gate");
                assertThat(sectionRevisions(left)).isEqualTo(sectionRevisions(right));
                assertThat(data(request(apiPort, "GET", gatePath + "/review", token, null, null), 200))
                        .isEqualTo(data(request(replicaPort, "GET", gatePath + "/review", token, null, null), 200));

                var root = data(request(replicaPort, "POST", gatePath + "/review-comments", reviewerToken, Map.of(
                        "body", "cluster comment", "client_request_id", UUID.randomUUID()), null), 200);
                left = assertSectionUpdate(firstStream, run, left, "gate");
                right = assertSectionUpdate(secondStream, run, right, "gate");
                assertThat(sectionRevisions(left)).isEqualTo(sectionRevisions(right));
                assertThat(data(request(apiPort, "GET", gatePath + "/review-comments", token, null, null), 200).get(0))
                        .isEqualTo(root);

                var reply = data(request(replicaPort, "POST", gatePath + "/review-comments/" + root.path("id").asText() + "/replies",
                        token, Map.of("body", "cluster reply", "client_request_id", UUID.randomUUID()), null), 200);
                left = assertSectionUpdate(firstStream, run, left, "gate");
                right = assertSectionUpdate(secondStream, run, right, "gate");
                assertThat(sectionRevisions(left)).isEqualTo(sectionRevisions(right));
                var discussion = data(request(apiPort, "GET", gatePath + "/review-comments", token, null, null), 200);
                assertThat(discussion).isEqualTo(data(request(replicaPort, "GET", gatePath + "/review-comments",
                        token, null, null), 200));
                assertThat(discussion.get(0).path("replies").get(0)).isEqualTo(reply);
                assertThat(request(replicaPort, "GET", gatePath + "/review-comments", outsiderToken, null, null).statusCode())
                        .isEqualTo(404);

                var accepted = data(request(replicaPort, "POST", gatePath + "/review-decision", reviewerToken, Map.of(
                        "expected_cycle_version", review.path("cycle").path("version").asLong(),
                        "reviewer_role", "QA", "verdict", "APPROVE", "comment", "accepted",
                        "client_request_id", UUID.randomUUID()), null), 202);
                String commandPath = "/api/gates/" + approval + "/commands/" + accepted.path("command_id").asText();
                waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.WAITING_EXTERNAL_GATE);
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbcTemplate.queryForList(
                        "SELECT id FROM external_gate_execution WHERE run_id=? AND status='WAITING'", UUID.class, run)).hasSize(1));
                UUID gate = jdbcTemplate.queryForObject("SELECT id FROM external_gate_execution WHERE run_id=?", UUID.class, run);
                assertThat(posts.get()).isEqualTo(1);
                var waitingFirst = assertRunUpdate(firstStream, run, update ->
                        RunStatus.WAITING_EXTERNAL_GATE.name().equals(update.path("status").asText()));
                var waitingSecond = assertRunUpdate(secondStream, run, update ->
                        RunStatus.WAITING_EXTERNAL_GATE.name().equals(update.path("status").asText()));
                for (String section : List.of("gate", "audit", "externalGate")) {
                    assertThat(sectionRevisions(waitingFirst).path(section).asLong())
                            .isGreaterThan(sectionRevisions(left).path(section).asLong());
                    assertThat(sectionRevisions(waitingSecond).path(section).asLong())
                            .isGreaterThan(sectionRevisions(right).path(section).asLong());
                }
                for (int api : List.of(apiPort, replicaPort)) {
                    assertThat(data(request(api, "GET", commandPath, token, null, null), 200).path("status").asText())
                            .isEqualTo("applied");
                }
                // Both API replicas admit the same terminal observation; only the owner may apply it.
                String event = UUID.randomUUID().toString();
                String callbackToken = adapter.path("callback_token").asText();
                var simultaneous = new CyclicBarrier(2);
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var callbackLeft = pool.submit(() -> {
                        simultaneous.await(5, TimeUnit.SECONDS);
                        return callback(apiPort, run, gate, callbackToken, event);
                    });
                    var callbackRight = pool.submit(() -> {
                        simultaneous.await(5, TimeUnit.SECONDS);
                        return callback(replicaPort, run, gate, callbackToken, event);
                    });
                    assertThat(List.of(callbackLeft.get(12, TimeUnit.SECONDS), callbackRight.get(12, TimeUnit.SECONDS)))
                            .containsExactlyInAnyOrder("accepted", "duplicate");
                }
                waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.COMPLETED);
                var completedFirst = assertRunUpdate(firstStream, run, update ->
                        RunStatus.COMPLETED.name().equals(update.path("status").asText()));
                var completedSecond = assertRunUpdate(secondStream, run, update ->
                        RunStatus.COMPLETED.name().equals(update.path("status").asText()));
                assertThat(hookRequested.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(data(request(apiPort, "GET", "/api/runs/" + run + "/outbound-records",
                        token, null, null), 200).isEmpty()).isTrue();
                releaseHook.countDown();
                var deliveredFirst = assertSectionUpdate(firstStream, run, completedFirst, "outboundHooks");
                var deliveredSecond = assertSectionUpdate(secondStream, run, completedSecond, "outboundHooks");
                assertThat(sectionRevisions(deliveredFirst)).isEqualTo(sectionRevisions(deliveredSecond));
                for (String section : List.of("audit", "externalGate")) {
                    assertThat(sectionRevisions(completedFirst).path(section).asLong())
                            .isGreaterThan(sectionRevisions(waitingFirst).path(section).asLong());
                    assertThat(sectionRevisions(completedSecond).path(section).asLong())
                            .isGreaterThan(sectionRevisions(waitingSecond).path(section).asLong());
                }
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM external_gate_callback WHERE execution_id=?",
                        Integer.class, gate)).isEqualTo(1);
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='external_gate_resolved'",
                        Integer.class, run)).isEqualTo(1);
                assertThat(jdbcTemplate.queryForObject("SELECT route FROM external_gate_execution WHERE id=?", String.class, gate))
                        .isEqualTo("on_success");
                assertThat(posts.get()).isEqualTo(1);
                assertThat(publicRunStatus(apiPort, token, run)).isEqualTo("completed");
                assertThat(publicRunStatus(replicaPort, token, run)).isEqualTo("completed");
                assertCallbackRunReads(apiPort, token, run);
                assertCallbackRunReads(replicaPort, token, run);
            } finally {
                first.disconnect();
                second.disconnect();
            }
            assertRunEventsRecovery(replica, token, run);
            return run;
        } finally {
            releaseHook.countDown();
            properties.setPublicBaseUrl(oldBaseUrl);
            provider.stop(0);
        }
    }

    private HttpURLConnection openRunEvents(int port, String token, UUID run) throws IOException {
        var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/api/events/runs?runId=" + run)
                .toURL().openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "text/event-stream");
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(15000);
        assertThat(connection.getResponseCode()).isEqualTo(200);
        assertThat(connection.getContentType()).startsWith("text/event-stream");
        return connection;
    }

    private JsonNode assertRunSnapshot(int api, String token, UUID run, RunStatus status) throws IOException {
        var connection = openRunEvents(api, token, run);
        try (var stream = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            return assertRunSnapshot(stream, run, status);
        } finally {
            connection.disconnect();
        }
    }

    private void assertHiddenRunSnapshot(int api, String token, UUID run) throws IOException {
        var connection = openRunEvents(api, token, run);
        try (var stream = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            assertThat(stream.readLine()).isEqualTo("event:run.snapshot");
            String data = stream.readLine();
            assertThat(data).startsWith("data:");
            assertThat(objectMapper.readTree(data.substring("data:".length())).path("runs")).isEmpty();
        } finally {
            connection.disconnect();
        }
    }

    private JsonNode assertRunSnapshot(BufferedReader stream, UUID run, RunStatus status) throws IOException {
        assertThat(stream.readLine()).isEqualTo("event:run.snapshot");
        String data = stream.readLine();
        assertThat(data).startsWith("data:");
        var snapshot = objectMapper.readTree(data.substring("data:".length()));
        assertThat(snapshot.path("runs").size()).isEqualTo(1);
        assertThat(snapshot.path("runs").get(0).path("runId").asText()).isEqualTo(run.toString());
        var projection = snapshot.path("runs").get(0);
        assertThat(projection.path("status").asText()).isEqualTo(status.name());
        sectionRevisions(projection);
        return projection;
    }

    private JsonNode assertRunUpdate(BufferedReader stream, UUID run, Predicate<JsonNode> expected) throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            String line = stream.readLine();
            if (line == null) break;
            if (!line.equals("event:run.updated")) continue;
            String data = stream.readLine();
            assertThat(data).startsWith("data:");
            var update = objectMapper.readTree(data.substring("data:".length()));
            assertThat(update.path("runId").asText()).isEqualTo(run.toString());
            sectionRevisions(update);
            if (expected.test(update)) return update;
        }
        throw new AssertionError("The API replica did not stream the expected update for Run " + run);
    }

    private JsonNode sectionRevisions(JsonNode projection) {
        var sections = projection.path("sectionRevisions");
        assertThat(sections.path("schemaVersion").asInt()).isEqualTo(1);
        for (String section : List.of("gate", "audit", "externalGate", "outboundHooks", "pullRequests")) {
            assertThat(sections.path(section).asLong(-1)).isBetween(0L, projection.path("revision").asLong());
        }
        return sections;
    }

    private JsonNode assertSectionUpdate(BufferedReader stream, UUID run, JsonNode previous, String section) throws IOException {
        long revision = sectionRevisions(previous).path(section).asLong();
        return assertRunUpdate(stream, run, update -> sectionRevisions(update).path(section).asLong() > revision);
    }

    private void assertCallbackRunReads(int api, String token, UUID run) throws Exception {
        assertThat(publicRunStatus(api, token, run)).isEqualTo("completed");
        assertThat(audit(api, token, run)).anySatisfy(entry ->
                assertThat(entry.path("event_type").asText()).isEqualTo("external_gate_resolved"));
        UUID approval = jdbcTemplate.queryForObject("SELECT id FROM gate_instances WHERE run_id=?", UUID.class, run);
        String gatePath = "/api/runtime/gates/" + approval;
        assertThat(data(request(api, "GET", gatePath + "/review", token, null, null), 200).path("phase").asText())
                .isEqualTo("APPROVED");
        var comments = data(request(api, "GET", gatePath + "/review-comments", token, null, null), 200);
        assertThat(comments).hasSize(1);
        assertThat(comments.get(0).path("body").asText()).isEqualTo("cluster comment");
        assertThat(comments.get(0).path("replies").get(0).path("body").asText()).isEqualTo("cluster reply");
        var externalGates = data(request(api, "GET", "/api/runs/" + run + "/external-gates", token, null, null), 200);
        assertThat(externalGates).hasSize(1);
        assertThat(externalGates.get(0).path("route").asText()).isEqualTo("on_success");
        var records = data(request(api, "GET", "/api/runs/" + run + "/outbound-records", token, null, null), 200);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).path("http_status").asInt()).isEqualTo(204);
    }

    private void assertRunEventsRecovery(ConfigurableApplicationContext replica, String token, UUID run) throws Exception {
        int replicaPort = port(replica);
        var firstFeed = apiContext.getBean(RunEventFeed.class);
        var secondFeed = replica.getBean(RunEventFeed.class);
        long firstGeneration = firstFeed.state().generation();
        long secondGeneration = secondFeed.state().generation();
        var firstConnection = openRunEvents(apiPort, token, run);
        var secondConnection = openRunEvents(replicaPort, token, run);
        try (var firstStream = new BufferedReader(new InputStreamReader(firstConnection.getInputStream(), StandardCharsets.UTF_8));
             var secondStream = new BufferedReader(new InputStreamReader(secondConnection.getInputStream(), StandardCharsets.UTF_8))) {
            assertRunSnapshot(firstStream, run, RunStatus.COMPLETED);
            assertRunSnapshot(secondStream, run, RunStatus.COMPLETED);
            var terminated = jdbcTemplate.queryForList("""
                    SELECT pg_terminate_backend(pid) FROM pg_stat_activity
                      WHERE application_name = 'hgsdlc-event-listener'
                    """, Boolean.class);
            assertThat(terminated).hasSizeGreaterThanOrEqualTo(2).containsOnly(true);
            assertResyncEvent(firstStream);
            assertResyncEvent(secondStream);
        } finally {
            firstConnection.disconnect();
            secondConnection.disconnect();
        }
        await().atMost(Duration.ofSeconds(15)).until(() -> firstFeed.state().ready() && secondFeed.state().ready()
                && firstFeed.state().generation() > firstGeneration && secondFeed.state().generation() > secondGeneration);
        var first = assertRunSnapshot(apiPort, token, run, RunStatus.COMPLETED);
        var second = assertRunSnapshot(replicaPort, token, run, RunStatus.COMPLETED);
        assertThat(sectionRevisions(first)).isEqualTo(sectionRevisions(second));

        try {
            setting("runtime.events.runs.enabled", "false");
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(runEventsStatus(apiPort, token, run)).isEqualTo(204);
                assertThat(runEventsStatus(replicaPort, token, run)).isEqualTo(204);
            });
            assertCallbackRunReads(apiPort, token, run);
            assertCallbackRunReads(replicaPort, token, run);
        } finally {
            setting("runtime.events.runs.enabled", "true");
        }
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(runEventsStatus(apiPort, token, run)).isEqualTo(200);
            assertThat(runEventsStatus(replicaPort, token, run)).isEqualTo(200);
        });
        assertThat(sectionRevisions(assertRunSnapshot(replicaPort, token, run, RunStatus.COMPLETED)))
                .isEqualTo(sectionRevisions(first));
    }

    private void assertResyncEvent(BufferedReader stream) throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            String line = stream.readLine();
            if (line == null) break;
            if (line.equals("event:run.resync-required")) return;
        }
        throw new AssertionError("The API replica did not invalidate its Run event subscription");
    }

    private void assertRunEventsRevoked(int replicaPort, String token, UUID actor, UUID otherTeam, UUID run)
            throws Exception {
        var first = openRunEvents(apiPort, token, run);
        var second = openRunEvents(replicaPort, token, run);
        try (var firstStream = new BufferedReader(new InputStreamReader(first.getInputStream(), StandardCharsets.UTF_8));
             var secondStream = new BufferedReader(new InputStreamReader(second.getInputStream(), StandardCharsets.UTF_8))) {
            assertRunSnapshot(firstStream, run, RunStatus.COMPLETED);
            assertRunSnapshot(secondStream, run, RunStatus.COMPLETED);
            jdbcTemplate.update("UPDATE users SET team_id=? WHERE id=?", otherTeam, actor);
            assertResyncEvent(firstStream);
            assertResyncEvent(secondStream);
        } finally {
            first.disconnect();
            second.disconnect();
        }
        for (int api : List.of(apiPort, replicaPort)) {
            assertThat(request(api, "GET", "/api/runs/" + run + "/outbound-records", token, null, null).statusCode())
                    .isEqualTo(404);
            assertHiddenRunSnapshot(api, token, run);
        }
    }

    private int runEventsStatus(int api, String token, UUID run) throws IOException {
        var connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + api + "/api/events/runs?runId=" + run)
                .toURL().openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "text/event-stream");
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try {
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    private JsonNode assertPartialPrObservation(int replicaPort, String token, UUID run, UUID scmProvider,
                                                WorkerNode owner, JdbcSchedulerInvocationJournal journal,
                                                SchedulerTarget target, HttpSchedulerWorkerDelivery delivery) throws Exception {
        var scm = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        var requests = new AtomicInteger();
        scm.createContext("/repos/org/main/pulls/1", exchange -> {
            requests.incrementAndGet();
            byte[] body = """
                    {"merged":true,"state":"closed","merge_commit_sha":"abc123"}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        scm.createContext("/repos/org/web/pulls/2", exchange -> {
            requests.incrementAndGet();
            byte[] body = """
                    {"merged":false,"state":"open"}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        scm.start();
        try {
            jdbcTemplate.update("UPDATE scm_providers SET api_base_url=? WHERE id=?",
                    "http://127.0.0.1:" + scm.getAddress().getPort(), scmProvider);
            // Arrange an awaiting-merge PR group. The real scheduler still fetches and commits its observations.
            var bindings = owner.context().getBean(RunRepositoryRepository.class);
            var firstRepo = bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(run).getFirst();
            bindings.updatePublishState(run, firstRepo.getAlias(), RunPublishStatus.SUCCEEDED, RunPublishStatus.SUCCEEDED,
                    RunPublishStatus.SUCCEEDED, "source-sha", "https://github.com/org/main/pull/1", 1);
            bindings.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run).alias("web")
                    .repoUrl("https://github.com/org/web.git").targetBranch("main").workBranch("work").selectionOrder(1)
                    .publishStatus(RunPublishStatus.SUCCEEDED).pushStatus(RunPublishStatus.SUCCEEDED)
                    .prStatus(RunPublishStatus.SUCCEEDED).prUrl("https://github.com/org/web/pull/2").prNumber(2)
                    .createdAt(Instant.now()).updatedAt(Instant.now()).build()));
            jdbcTemplate.update("UPDATE runs SET status='AWAITING_MERGE', publish_status='RUNNING' WHERE id=?", run);

            var first = openRunEvents(apiPort, token, run);
            var second = openRunEvents(replicaPort, token, run);
            try (var firstStream = new BufferedReader(new InputStreamReader(first.getInputStream(), StandardCharsets.UTF_8));
                 var secondStream = new BufferedReader(new InputStreamReader(second.getInputStream(), StandardCharsets.UTF_8))) {
                var previousFirst = assertRunSnapshot(firstStream, run, RunStatus.AWAITING_MERGE);
                var previousSecond = assertRunSnapshot(secondStream, run, RunStatus.AWAITING_MERGE);
                var task = SchedulerTaskData.create(SchedulerJobName.PR_QUEUE, target.workerId(), Instant.now());
                journal.createOrRead(task);
                journal.bindTarget(task.invocationId(), target);
                assertThat(delivery.execute(task, target).httpStatus()).isIn(200, 202);
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(journal.find(task.invocationId()).orElseThrow().state())
                                .isEqualTo(SchedulerExecutionState.SUCCEEDED));
                var observedFirst = assertSectionUpdate(firstStream, run, previousFirst, "pullRequests");
                var observedSecond = assertSectionUpdate(secondStream, run, previousSecond, "pullRequests");
                assertThat(sectionRevisions(observedFirst)).isEqualTo(sectionRevisions(observedSecond));
                assertThat(observedFirst.path("status").asText()).isEqualTo(RunStatus.AWAITING_MERGE.name());
                assertThat(observedSecond.path("status").asText()).isEqualTo(RunStatus.AWAITING_MERGE.name());
                var states = prStates(apiPort, token, run);
                assertThat(states).hasSize(2);
                assertThat(states.get(0).path("merged").asBoolean()).isTrue();
                assertThat(states.get(0).path("merge_commit_sha").asText()).isEqualTo("abc123");
                assertThat(states.get(1).path("merged").asBoolean()).isFalse();
                assertThat(states.get(1).path("unavailable").asBoolean()).isFalse();
                assertThat(prStates(replicaPort, token, run)).isEqualTo(states);
                assertThat(requests.get()).isEqualTo(2);
                return states;
            } finally {
                first.disconnect();
                second.disconnect();
            }
        } finally {
            scm.stop(0);
        }
    }

    private JsonNode prStates(int api, String token, UUID run) throws Exception {
        return data(request(api, "GET", "/api/runs/" + run + "/pr-states", token, null, null), 200);
    }

    private String callback(int port, UUID run, UUID gate, String token, String event) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/api/external-gates/callback/" + run + "/" + gate))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token)
                .header("X-HGSDLC-Event-Id", event).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"success\"}")).build();
        return data(http.send(request, HttpResponse.BodyHandlers.ofString()), 202).path("result").asText();
    }

    private void assertAuthenticationRequired(int replicaPort, WorkerNode owner, UUID runId) throws Exception {
        assertThat(request(replicaPort, "GET", filePath(runId), null, null, null).statusCode()).isEqualTo(401);
        var identity = Map.of("worker_id", owner.identity().workerId(), "incarnation_id", owner.identity().incarnationId());
        String workerPath = "/internal/worker/runs/" + runId;
        int ownerPort = port(owner.context());
        assertThat(request(ownerPort, "POST", workerPath + "/tree", null, identity, null).statusCode()).isEqualTo(401);
        assertThat(request(ownerPort, "POST", workerPath + "/wake", null, identity, null).statusCode()).isEqualTo(401);
    }

    private void assertLoopbackWakeDoesNotTrustForwardedAddresses(WorkerNode worker, UUID runId) throws Exception {
        String path = "/internal/worker/runs/" + runId;
        int ownerPort = port(worker.context());
        var identity = Map.of("worker_id", worker.identity().workerId(), "incarnation_id", worker.identity().incarnationId());
        assertThat(request(ownerPort, "POST", path + "/tree", null, identity, null).statusCode()).isEqualTo(401);
        assertThat(request(ownerPort, "GET", path + "/wake", null, null, null).statusCode()).isEqualTo(401);

        var context = (WebApplicationContext) worker.context();
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        mvc.perform(post(path + "/wake").with(request -> {
                    request.setRemoteAddr("192.0.2.7");
                    request.setLocalAddr("127.0.0.1");
                    return request;
                }).header("X-Forwarded-For", "127.0.0.1").contentType("application/json")
                .content(objectMapper.writeValueAsString(identity))).andExpect(status().isUnauthorized());
    }

    private void assertUnsupportedProtocolOnDrainingWorker(WorkerNode worker, UUID runId, String token) throws Exception {
        var address = URI.create("http://127.0.0.1:" + port(worker.context()) + "/internal/worker/runs/" + runId + "/tree");
        var request = HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token)
                .header("X-HGSDLC-Worker-Protocol-Version", "2")
                .header("Content-Type", "multipart/form-data")
                .POST(HttpRequest.BodyPublishers.ofString("missing multipart boundary"))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(response.body()).path("error").path("code").asText())
                .isEqualTo("UNSUPPORTED_WORKER_PROTOCOL_VERSION");
        assertThat(response.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).contains("1");
    }

    private HttpResponse<String> wake(WorkerNode worker, UUID runId, Identity identity) throws Exception {
        return request(port(worker.context()), "POST", "/internal/worker/runs/" + runId + "/wake", null,
                Map.of("worker_id", identity.workerId(), "incarnation_id", identity.incarnationId()), null);
    }

    private JsonNode audit(int port, String token, UUID runId) throws Exception {
        return data(request(port, "GET", "/api/runs/" + runId + "/audit", token, null, null), 200);
    }

    private int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private WorkspaceProcess startWorkspaceProcess(String fixture, String workerId, Path workspace,
            UUID volumeId) throws Exception {
        boolean launchWorker = "launch-worker".equals(fixture);
        String role = launchWorker ? "worker" : fixture;
        // The shipping worker uses Linux process supervision. macOS supports the embedded standalone owner.
        boolean packagedRole = OS.LINUX.isCurrentOs();
        String classpath = System.getProperty("hgsdlc.test.workspace." + (packagedRole ? role : fixture) + ".classpath");
        assertThat(classpath).as("%s test classpath", fixture).isNotBlank();
        String mainClass = packagedRole ? ("api".equals(role) ? "ApiApplication" : "WorkerApplication") : switch (fixture) {
            case "api" -> "WorkspaceApiProcess";
            case "worker" -> "WorkspaceWorkerProcess";
            case "launch-worker" -> "WorkspaceLaunchWorkerProcess";
            default -> throw new IllegalArgumentException("Unknown workspace fixture: " + fixture);
        };
        Path readyFile = tempDir.resolve(fixture + "-workspace-ready");
        Path log = tempDir.resolve(fixture + "-workspace.log");
        int port;
        try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            port = reservation.getLocalPort();
        }
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                launchWorker ? "-Xmx512m" : "-Xmx384m", "-cp", classpath, "ru.hgd.sdlc.bootstrap." + mainClass,
                "--server.address=127.0.0.1", "--server.port=" + port,
                "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                "--spring.profiles.active=" + (launchWorker && !packagedRole ? "test" : "workspace-fixture"),
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--hgsdlc.application.role=" + role, "--hgsdlc.workspace-fixture.ready-file=" + readyFile));
        if ("worker".equals(role)) {
            command.add("--HGSDLC_AGENT_PROFILE_FILE=" + StandaloneTestEnvironment.workerProfile());
            command.addAll(List.of("--hgsdlc.worker.id=" + workerId, "--hgsdlc.worker.workspace-root=" + workspace,
                    "--hgsdlc.worker.workspace-volume-id=" + volumeId, "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port));
        }
        if (packagedRole) {
            command.addAll(List.of("--spring.config.import=classpath:scm-defaults.properties",
                    "--auth.initialization.mode=none",
                    "--management.endpoint.health.probes.enabled=true",
                    "--management.endpoint.health.group.readiness.include=readinessState,db,workerWriterFence",
                    "--server.forward-headers-strategy=none", "--hgsdlc.worker.execution-profile-key=split-http"));
            if ("worker".equals(role)) {
                command.add("--hgsdlc.process-supervisor.path=" + supervisorPath());
                command.add("--hgsdlc.worker.local-wake-enabled=true");
            }
        } else if (launchWorker) {
            command.addAll(List.of("--hgsdlc.worker.local-wake-enabled=true",
                    "--server.forward-headers-strategy=none", "--hgsdlc.worker.execution-profile-key=split-http"));
        } else {
            command.add("--spring.config.import=classpath:scm-defaults.properties");
        }
        var builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("SPRING_DATASOURCE_URL", POSTGRES.getJdbcUrl());
        builder.environment().put("SPRING_DATASOURCE_USERNAME", POSTGRES.getUsername());
        builder.environment().put("SPRING_DATASOURCE_PASSWORD", POSTGRES.getPassword());
        var process = new WorkspaceProcess(builder.start(), port);
        try {
            await().atMost(Duration.ofSeconds(40)).until(() -> !process.process().isAlive()
                    || (packagedRole ? isReady(port) : Files.exists(readyFile)));
            assertThat(packagedRole ? isReady(port) : Files.exists(readyFile))
                    .as("%s fixture startup", fixture).isTrue();
            return process;
        } catch (Exception | Error failure) {
            try {
                process.close();
            } catch (Exception closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            try {
                failure.addSuppressed(new IllegalStateException(fixture + " fixture log:\n"
                        + Files.readString(log).replace(POSTGRES.getPassword(), "<redacted>")));
            } catch (IOException logFailure) {
                failure.addSuppressed(logFailure);
            }
            throw failure;
        }
    }

    private boolean isReady(int port) throws InterruptedException {
        var probe = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health/readiness"))
                .timeout(Duration.ofSeconds(2)).GET().build();
        try {
            return http.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private record WorkspaceProcess(Process process, int port) implements AutoCloseable {
        @Override
        public void close() throws InterruptedException {
            if (process.isAlive()) {
                process.destroy();
                if (!process.waitFor(20, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    if (!process.waitFor(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Workspace fixture process did not stop");
                    }
                }
            }
        }
    }

    private WorkerNode startWorker(String name, boolean localWake, String... extraArgs) throws Exception {
        Path root = Files.createDirectory(tempDir.resolve(name)).toRealPath();
        UUID volumeId = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volumeId.toString());
        return startLocalOwner(name, root, volumeId, localWake, "worker", extraArgs);
    }

    private WorkerNode startWorker(String name, Path root, UUID volumeId, boolean localWake) throws Exception {
        return startLocalOwner(name, root, volumeId, localWake, "worker");
    }

    private WorkerNode startLocalOwner(String name, Path root, UUID volumeId, boolean localWake, String role,
            String... extraArgs) throws Exception {
        boolean worker = "worker".equals(role);
        boolean macWorker = worker && OS.MAC.isCurrentOs();
        var application = StandaloneTestEnvironment.application(worker ? WorkerApplication.class : HgdSdlcApplication.class);
        ConfigurableApplicationContext context = null;
        WorkerWorkspaceLease lease = null;
        try {
            if (macWorker) {
                var resources = openMacWorkspace(name, root, volumeId);
                lease = resources.lease();
                application.initializers(candidate -> candidate.addBeanFactoryPostProcessor(beans -> {
                    ((BeanDefinitionRegistry) beans).removeBeanDefinition("workerProcessResources");
                    beans.registerSingleton("workerProcessResources", resources);
                }));
            }
            int port;
            try (var reservation = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
                port = reservation.getLocalPort();
            }
            var arguments = new ArrayList<>(List.of("--server.address=127.0.0.1", "--server.port=" + port,
                            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                            "--spring.datasource.username=" + POSTGRES.getUsername(),
                            "--spring.datasource.password=" + POSTGRES.getPassword(),
                            "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                            "--hgsdlc.application.role=" + role,
                            "--hgsdlc.worker.id=" + name, "--hgsdlc.worker.workspace-root=" + root,
                            "--hgsdlc.worker.workspace-volume-id=" + volumeId,
                            "--hgsdlc.worker.local-wake-enabled=" + localWake,
                            "--hgsdlc.process-supervisor.path=" + supervisorPath(),
                            "--server.forward-headers-strategy=none",
                            "--hgsdlc.worker.execution-profile-key=split-http",
                            "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port));
            for (String extra : extraArgs) {
                int equals = extra.indexOf('=');
                if (equals > 0) {
                    String prefix = extra.substring(0, equals + 1);
                    arguments.removeIf(existing -> existing.startsWith(prefix));
                }
                arguments.add(extra);
            }
            context = application.run(arguments.toArray(String[]::new));
            var resources = context.getBean(WorkerProcessConfiguration.WorkerProcessResources.class);
            lease = resources.lease();
            var registration = context.getBean(WorkerRegistrationSession.class);
            assertThat(context.getBean(RunActivityRegistry.class)).isSameAs(resources.processes().activities());
            assertThat(registration.acceptsWork()).isTrue();
            var registered = registry.findByWorkerId(name).orElseThrow();
            assertThat(registered.state()).isEqualTo(State.READY);
            assertThat(registered.settingsAppliedRevision()).isEqualTo(jdbcTemplate.queryForObject("""
                    SELECT CAST(setting_value AS BIGINT) FROM system_settings
                    WHERE setting_key = '_internal.settings_revision'
                    """, Long.class));
            assertThat(registered.settingsApplyJson()).contains("applied_at");
            return new WorkerNode(context, registration.identity(), root, lease);
        } catch (Exception | Error failure) {
            if (context != null) {
                context.close();
            }
            if (lease != null) {
                lease.close();
            }
            throw failure;
        }
    }

    private WorkerProcessConfiguration.WorkerProcessResources openMacWorkspace(String name, Path root, UUID volumeId) {
        try {
            var lease = WorkerWorkspaceLease.acquire(root, volumeId, name);
            try {
                var previous = registry.findByWorkerId(name);
                lease.bindWorkspace(previous.map(entry -> entry.registration().workspaceBindingId()).orElse(null),
                        previous.isPresent());
                var tickets = new LaunchTicketStore(lease.launchDirectory(), volumeId, name, new ObjectMapper());
                var processes = new WorkerRunProcesses(lease, volumeId, new Identity(name, UUID.randomUUID()),
                        new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
                return new WorkerProcessConfiguration.WorkerProcessResources(root, lease, processes);
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    lease.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot prepare the macOS worker workspace", failure);
        }
    }

    private Path awaitOwnedWorkspace(WorkerNode worker, UUID runId, String content) throws IOException {
        var ready = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        Path root = Path.of(ready.getWorkspaceRoot());
        assertThat(root).isEqualTo(worker.root().resolve("runs").resolve(runId.toString()));
        Files.writeString(root.resolve(OWNER_FILE), content);
        return root;
    }

    private long routeReads() {
        return mockingDetails(registry).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("findRoutes")).count();
    }

    private void setting(String key, String value) {
        jdbcTemplate.update("""
                INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                VALUES (?, ?, now(), 'split-test')
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value
                """, key, value);
    }

    private String loginOverHttp(String username, String password) throws Exception {
        var result = request("POST", "/api/auth/login", null, Map.of("username", username, "password", password), null);
        return data(result, 200).path("token").asText();
    }

    private UUID launch(String token, UUID project, String flowName) throws Exception {
        var result = request("POST", "/api/runs", token, Map.of("project_id", project,
                "flow_canonical_name", flowName, "feature_request", "Verify split owner I/O",
                "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local"), UUID.randomUUID().toString());
        return UUID.fromString(data(result, 201).path("run_id").asText());
    }

    private void assertTree(String token, UUID runId) throws Exception {
        assertTree(apiPort, token, runId);
    }

    private void assertTree(int port, String token, UUID runId) throws Exception {
        var tree = tree(port, token, runId);
        assertThat(tree.path("workspace_ready").asBoolean()).isTrue();
        assertThat(tree.path("nodes")).anySatisfy(node -> assertThat(node.path("name").asText()).isEqualTo("owner.txt"));
    }

    private JsonNode tree(int port, String token, UUID runId) throws Exception {
        return data(request(port, "GET", treePath(runId), token, null, null), 200);
    }

    private String treePath(UUID runId) {
        return "/api/runs/" + runId + "/tree?path=main";
    }

    private JsonNode file(String token, UUID runId) throws Exception {
        return file(apiPort, token, runId);
    }

    private JsonNode file(int port, String token, UUID runId) throws Exception {
        return data(request(port, "GET", filePath(runId), token, null, null), 200);
    }

    private HttpResponse<String> edit(String token, UUID runId, String content, String hash) throws Exception {
        return edit(apiPort, token, runId, content, hash);
    }

    private HttpResponse<String> edit(int port, String token, UUID runId, String content, String hash) throws Exception {
        return request(port, "PUT", filePath(runId), token, Map.of("content", content, "base_hash", hash), null);
    }

    private String filePath(UUID runId) {
        return "/api/runs/" + runId + "/file?path=" + OWNER_FILE;
    }

    private HttpResponse<String> request(String method, String path, String token, Map<String, ?> body, String key)
            throws Exception {
        return request(apiPort, method, path, token, body, key);
    }

    private HttpResponse<String> request(int port, String method, String path, String token, Map<String, ?> body,
            String key) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            assertThat(token).isNotBlank();
            builder.header("Authorization", "Bearer " + token);
        }
        if (key != null) {
            builder.header("Idempotency-Key", key);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response, int status) throws IOException {
        var envelope = objectMapper.readTree(response.body());
        assertThat(response.statusCode()).as("%s %s\n%s", response.request().method(), response.uri(),
                envelope.path("error").path("message").asText()).isEqualTo(status);
        return envelope.path("data");
    }

    private String waitingInputFlow() {
        return """
                id: split-http
                version: "1.0"
                canonical_name: split-http@1.0
                title: Split workspace test
                status: published
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare answer
                    type: command
                    instruction: printf 'draft answer'
                    execution_context: []
                    produced_artifacts:
                      - {scope: run, path: answer.txt, required: true}
                    expected_mutations: []
                    on_success: {transition: input}
                  - id: input
                    title: Wait for input
                    type: human_input
                    instruction: Await input.
                    allowed_roles: [DEV]
                    execution_context:
                      - {type: artifact_ref, node_id: prepare, path: answer.txt, scope: run,
                         required: true, modifiable: true, transfer_mode: by_ref}
                    produced_artifacts:
                      - {scope: run, path: answer.txt, required: true}
                    expected_mutations: []
                    on_submit: {transition: complete}
                    on_rework: {transition: prepare}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
    }

    private record WorkerNode(ConfigurableApplicationContext context, Identity identity, Path root,
                              WorkerWorkspaceLease lease) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                context.close();
            } finally {
                lease.close();
            }
        }
    }
}
