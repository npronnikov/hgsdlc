package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.ContentCachingResponseWrapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.internal.worker.WorkerHttpClient;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceHealth;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@DirtiesContext
@AutoConfigureMockMvc
@Import(BenchmarkCommandReceiptsPostgresTest.LostResponseConfiguration.class)
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false"})
class BenchmarkCommandReceiptsPostgresTest extends RuntimeIntegrationTestBase {
    private static final AtomicReference<LostResponse> LOST_RESPONSE = new AtomicReference<>();
    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @LocalServerPort int apiPort;
    @SpyBean RunModelResolutionService models;
    @SpyBean WorkerHttpClient workerTransport;
    @SpyBean IdempotencyRepository receipts;

    private final HttpClient http = HttpClient.newHttpClient();
    private final AtomicInteger ownerRequests = new AtomicInteger();
    private final AtomicReference<Pause> pause = new AtomicReference<>();
    private final List<UUID> sources = new ArrayList<>();
    private HttpServer sourceWorker;
    private ExecutorService ownerThreads;
    private UUID project;
    private UUID basket;
    private String workerId;
    private String flow;
    private String token;
    private User operator;

    @BeforeEach
    void seed() throws Exception {
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM run_workers WHERE worker_id LIKE 'benchmark-receipt-%'");
        configureRuntime(tempDir.resolve("catalog"), "");
        project = createProject("https://example.invalid/repository.git").getId();
        String flowId = "benchmark-receipt";
        flow = createPublishedFlow(flowId, """
                id: benchmark-receipt
                version: '1.0'
                canonical_name: benchmark-receipt@1.0
                title: Benchmark receipt flow
                start_node_id: done
                failure_node_id: done
                nodes:
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "done").getCanonicalName();
        operator = operator("benchmark-receipt-" + UUID.randomUUID());
        token = login(operator.getUsername(), "benchmark-test-password");
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(new AcpModelInfo("judge-model", "Judge model", ""));
        }).when(models).loadModels(anyString());
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return call.callRealMethod();
        }).when(workerTransport).inspectSource(any(), any(), anyLong(), any(), any());

        sourceWorker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ownerThreads = Executors.newCachedThreadPool();
        sourceWorker.setExecutor(ownerThreads);
        sourceWorker.createContext("/internal/worker/runs/", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                ownerRequests.incrementAndGet();
                var barrier = pause.get();
                if (barrier != null) {
                    barrier.entered().countDown();
                    if (!barrier.resume().await(15, TimeUnit.SECONDS)) throw new IOException("Owner barrier expired");
                }
                byte[] body = objectMapper.writeValueAsBytes(new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        sourceWorker.start();
        workerId = "benchmark-receipt-" + UUID.randomUUID();
        var root = Files.createDirectory(tempDir.resolve("worker")).toRealPath();
        jdbcTemplate.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key,settings_applied_revision)
                VALUES (?,? ,?,'READY',now(),4,?,'local',0)
                """, workerId, UUID.randomUUID(), "http://127.0.0.1:" + sourceWorker.getAddress().getPort(), root.toString());
        basket = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'["main"]','test',now(),now())
                """, basket, project, flow);
        for (int ordinal = 1; ordinal <= 2; ordinal++) {
            UUID source = UUID.randomUUID();
            sources.add(source);
            jdbcTemplate.update("""
                    INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,current_node_id,
                        feature_request,created_by,created_at,work_branch,gate_mode,launch_source,workspace_root,worker_id,
                        benchmark_protected)
                    VALUES (?,?,'main',?,'{}','COMPLETED','done',?,'test',now(),?,'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?,true)
                    """, source, project, flow, "case-" + ordinal, "benchmark-" + source,
                    root.resolve("runs").resolve(source.toString()).toString(), workerId);
            jdbcTemplate.update("""
                    INSERT INTO benchmark_basket_cases(id,basket_id,source_run_id,source_run_uuid,source_snapshot_hash,
                        source_manifest_json,feature_request,checked_at,health_status,created_at)
                    VALUES (?,?,?,?,?,'{}',?,now(),'HEALTHY',now() + (? * interval '1 second'))
                    """, UUID.randomUUID(), basket, source, source, ChecksumUtil.sha256("{}"), "case-" + ordinal, ordinal);
        }
    }

    @AfterEach
    void stopOwner() {
        var barrier = pause.getAndSet(null);
        if (barrier != null) barrier.resume().countDown();
        if (sourceWorker != null) sourceWorker.stop(0);
        if (ownerThreads != null) ownerThreads.shutdownNow();
        var lost = LOST_RESPONSE.getAndSet(null);
        if (lost != null) lost.release().countDown();
    }

    @Test
    void twoApisReplayAllThreeCommandsWithCurrentIdentityAndOriginalStatus() throws Exception {
        long deadlocks = deadlocks();
        try (var replica = startApiReplica()) {
            int second = port(replica);
            String copyPath = "/api/benchmark/baskets/" + basket + "/copy";
            String copyKey = key();
            JsonNode copied = concurrent(second, copyPath, null, copyKey);
            UUID copiedId = UUID.fromString(copied.path("id").asText());
            assertThat(copied.path("cases")).hasSize(2);
            assertThat(count("benchmark_baskets", "project_id", project)).isEqualTo(2);
            assertThat(count("benchmark_basket_cases", "basket_id", copiedId)).isEqualTo(2);
            assertReceipt(copyKey, "benchmark-basket-copy", copied);
            data(request(second, "POST", "/api/benchmark/baskets/" + copiedId + "/copy", null, copyKey), 409);
            JsonNode additionalCopy = data(request(second, "POST", copyPath, null, key()), 201);
            assertThat(additionalCopy.path("id")).isNotEqualTo(copied.path("id"));
            UUID temporarySource = UUID.fromString(additionalCopy.path("id").asText());
            String temporaryPath = "/api/benchmark/baskets/" + temporarySource + "/copy";
            String temporaryKey = key();
            data(request(second, "POST", temporaryPath, null, temporaryKey), 201);
            jdbcTemplate.update("DELETE FROM benchmark_baskets WHERE id=?", temporarySource);
            data(request(second, "POST", temporaryPath, null, temporaryKey), 404);

            String createPath = "/api/benchmark/benchmarks";
            String createKey = key();
            Map<String, Object> draft = draft(basket);
            JsonNode created = concurrent(second, createPath, draft, createKey);
            UUID definition = UUID.fromString(created.path("id").asText());
            assertThat(count("benchmarks", "project_id", project)).isEqualTo(1);
            assertReceipt(createKey, "benchmark-definition-create", created);
            data(request(second, "POST", createPath, draft(copiedId), createKey), 409);
            data(request(second, "POST", createPath, draft, key()), 409);
            assertThat(created.path("config").path("env").isEmpty()).isTrue();
            var competitors = blockedShortCommands(httpRequest(apiPort, "POST", createPath, draft(copiedId), key()),
                    httpRequest(second, "POST", createPath, draft(copiedId), key()));
            assertThat(List.of(competitors.first().get(20, TimeUnit.SECONDS).statusCode(),
                    competitors.second().get(20, TimeUnit.SECONDS).statusCode())).containsExactlyInAnyOrder(201, 409);
            assertThat(count("benchmarks", "basket_id", copiedId)).isEqualTo(1);

            String launchPath = createPath + "/" + definition + "/runs";
            String launchKey = key();
            Map<String, Object> launch = Map.of("resourceVersion", 0, "basketVersion", 0);
            JsonNode launched = concurrent(second, launchPath, launch, launchKey);
            UUID run = UUID.fromString(launched.path("id").asText());
            assertThat(launched.path("status").asText()).isEqualTo("RUNNING");
            assertThat(launched.path("cases")).hasSize(2);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(1);
            assertThat(count("benchmark_run_cases", "benchmark_run_id", run)).isEqualTo(2);
            assertThat(count("benchmark_judge_configs", "benchmark_run_id", run)).isEqualTo(1);
            assertReceipt(launchKey, "benchmark-run-launch", launched);
            data(request(second, "POST", launchPath, Map.of("resourceVersion", 1, "basketVersion", 0), launchKey), 409);
            var separateA = http.sendAsync(httpRequest(apiPort, "POST", launchPath, launch, key()), HttpResponse.BodyHandlers.ofString());
            var separateB = http.sendAsync(httpRequest(second, "POST", launchPath, launch, key()), HttpResponse.BodyHandlers.ofString());
            assertThat(data(separateA.get(20, TimeUnit.SECONDS), 201).path("id"))
                    .isNotEqualTo(data(separateB.get(20, TimeUnit.SECONDS), 201).path("id"))
                    .isNotEqualTo(launched.path("id"));

            jdbcTemplate.update("UPDATE run_workers SET state='UNREACHABLE' WHERE worker_id=?", workerId);
            jdbcTemplate.update("UPDATE projects SET status='ARCHIVED' WHERE id=?", project);
            int previousOwnerRequests = ownerRequests.get();
            List<Command> commands = List.of(new Command(copyPath, null, copyKey, copied),
                    new Command(createPath, draft, createKey, created), new Command(launchPath, launch, launchKey, launched));
            for (Command command : commands) {
                assertThat(data(request(second, "POST", command.path(), command.body(), command.key()), 201))
                        .isEqualTo(command.accepted());
                jdbcTemplate.update("UPDATE idempotency_keys SET actor_user_id=NULL,response_status=NULL WHERE idempotency_key=?",
                        command.key());
                assertThat(data(request(second, "POST", command.path(), command.body(), command.key()), 201))
                        .isEqualTo(command.accepted());
                jdbcTemplate.update("UPDATE idempotency_keys SET actor_user_id=?,response_status=201 WHERE idempotency_key=?",
                        operator.getId(), command.key());
            }
            assertThat(ownerRequests.get()).isEqualTo(previousOwnerRequests);
            data(request(second, "POST", launchPath, launch, key()), 400);

            operator.setEnabled(false);
            userRepository.save(operator);
            for (Command command : commands) {
                data(request(second, "POST", command.path(), command.body(), command.key()), 401);
            }
            operator.setEnabled(true);
            operator.setGlobalRole(null);
            operator.setTeamRole(TeamRole.QA);
            operator.setTeamId(createTeam("receipt-revoked").getId());
            operator.setRole(Role.QA);
            operator.setRoles(Set.of(Role.QA));
            userRepository.save(operator);
            for (Command command : commands) {
                data(request(second, "POST", command.path(), command.body(), command.key()), 403);
            }
            UUID previousActor = operator.getId();
            String username = operator.getUsername();
            userRepository.delete(operator);
            operator = operator(username);
            token = login(username, "benchmark-test-password");
            assertThat(operator.getId()).isNotEqualTo(previousActor);
            for (Command command : commands) {
                data(request(second, "POST", command.path(), command.body(), command.key()), 409);
                assertThat(jdbcTemplate.queryForObject("SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key=?",
                        UUID.class, command.key())).isEqualTo(previousActor);
                jdbcTemplate.update("UPDATE idempotency_keys SET actor_user_id=NULL,response_status=NULL WHERE idempotency_key=?",
                        command.key());
                data(request(second, "POST", command.path(), command.body(), command.key()), 409);
            }
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(3);
            assertThat(count("benchmarks", "project_id", project)).isEqualTo(2);
            assertThat(count("benchmark_baskets", "project_id", project)).isEqualTo(3);
        }
        assertThat(deadlocks()).isEqualTo(deadlocks);
    }

    @Test
    void rollbackAfterBusinessWritesLeavesNoReceiptAndReplayDoesNotRequireTheSourceWorker() throws Exception {
        try (var replica = startApiReplica()) {
            int second = port(replica);
            String copyPath = "/api/benchmark/baskets/" + basket + "/copy";
            String copyKey = key();
            jdbcTemplate.execute("""
                    ALTER TABLE benchmark_basket_cases ADD CONSTRAINT test_copy_second_case
                    CHECK (feature_request <> 'case-2' OR basket_id = '%s')
                    """.formatted(basket));
            try {
                data(request(apiPort, "POST", copyPath, null, copyKey), 500);
                assertThat(count("benchmark_baskets", "project_id", project)).isEqualTo(1);
                assertThat(count("idempotency_keys", "idempotency_key", copyKey)).isZero();
            } finally {
                jdbcTemplate.execute("ALTER TABLE benchmark_basket_cases DROP CONSTRAINT test_copy_second_case");
            }
            JsonNode copied = data(request(second, "POST", copyPath, null, copyKey), 201);
            assertThat(copied.path("cases")).hasSize(2);

            String createPath = "/api/benchmark/benchmarks";
            String createKey = key();
            rejectReceiptCompletion(createKey);
            try {
                data(request(apiPort, "POST", createPath, draft(basket), createKey), 500);
                assertThat(count("benchmarks", "project_id", project)).isZero();
                assertThat(count("idempotency_keys", "idempotency_key", createKey)).isZero();
            } finally {
                restoreReceiptCompletion();
            }
            JsonNode created = data(request(second, "POST", createPath, draft(basket), createKey), 201);
            UUID definition = UUID.fromString(created.path("id").asText());
            String launchPath = createPath + "/" + definition + "/runs";
            String launchKey = key();
            Map<String, Object> launch = Map.of("resourceVersion", 0, "basketVersion", 0);
            rejectReceiptCompletion(launchKey);
            try {
                data(request(apiPort, "POST", launchPath, launch, launchKey), 500);
                assertThat(count("benchmark_runs", "benchmark_id", definition)).isZero();
                assertThat(count("idempotency_keys", "idempotency_key", launchKey)).isZero();
            } finally {
                restoreReceiptCompletion();
            }
            JsonNode accepted = data(request(second, "POST", launchPath, launch, launchKey), 201);
            assertThat(accepted.path("cases")).hasSize(2);
            assertReceipt(launchKey, "benchmark-run-launch", accepted);
            UUID run = UUID.fromString(accepted.path("id").asText());
            assertThat(count("benchmark_judge_configs", "benchmark_run_id", run)).isEqualTo(1);
            jdbcTemplate.update("UPDATE run_workers SET state='UNREACHABLE' WHERE worker_id=?", workerId);
            int requests = ownerRequests.get();
            assertThat(data(request(apiPort, "POST", launchPath, launch, launchKey), 201)).isEqualTo(accepted);
            assertThat(ownerRequests.get()).isEqualTo(requests);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(1);
            String unavailableKey = key();
            data(request(apiPort, "POST", launchPath, launch, unavailableKey), 503);
            assertThat(count("idempotency_keys", "idempotency_key", unavailableKey)).isZero();
            jdbcTemplate.update("UPDATE run_workers SET state='READY',last_heartbeat_at=now() WHERE worker_id=?", workerId);
            assertThat(data(request(second, "POST", launchPath, launch, unavailableKey), 201).path("cases")).hasSize(2);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(2);
        }
    }

    @Test
    void concurrentUpdateDeleteAndSourcePurgeDuringExternalPreparationLeaveNoPartialLaunch() throws Exception {
        long deadlocks = deadlocks();
        String createPath = "/api/benchmark/benchmarks";
        var created = data(request(apiPort, "POST", createPath, draft(basket), key()), 201);
        UUID definition = UUID.fromString(created.path("id").asText());
        String definitionPath = createPath + "/" + definition;
        String launchPath = definitionPath + "/runs";
        try (var replica = startApiReplica()) {
            int second = port(replica);
            String staleKey = key();
            var barrier = pauseOwner();
            var pending = http.sendAsync(httpRequest(apiPort, "POST", launchPath,
                    Map.of("resourceVersion", 0, "basketVersion", 0), staleKey), HttpResponse.BodyHandlers.ofString());
            awaitOwner(barrier);
            try {
                data(request(second, "PUT", definitionPath, Map.of("resourceVersion", 0, "config", draft(basket)), null), 200);
            } finally {
                releaseOwner(barrier);
            }
            data(pending.get(20, TimeUnit.SECONDS), 409);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isZero();
            assertThat(count("idempotency_keys", "idempotency_key", staleKey)).isZero();

            String purgeKey = key();
            barrier = pauseOwner();
            pending = http.sendAsync(httpRequest(apiPort, "POST", launchPath,
                    Map.of("resourceVersion", 1, "basketVersion", 0), purgeKey), HttpResponse.BodyHandlers.ofString());
            awaitOwner(barrier);
            try {
                fixtureContext.getBean(RunCleanupTxService.class).purgeRunData(List.of(sources.getFirst()), Instant.now(), true,
                        operator.getUsername());
            } finally {
                releaseOwner(barrier);
            }
            data(pending.get(20, TimeUnit.SECONDS), 409);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isZero();
            assertThat(count("idempotency_keys", "idempotency_key", purgeKey)).isZero();

            // Remove the already purged case from the fixture, then delete the definition during preparation.
            jdbcTemplate.update("DELETE FROM benchmark_basket_cases WHERE source_run_uuid=?", sources.getFirst());
            String deleteKey = key();
            barrier = pauseOwner();
            pending = http.sendAsync(httpRequest(apiPort, "POST", launchPath,
                    Map.of("resourceVersion", 1, "basketVersion", 0), deleteKey), HttpResponse.BodyHandlers.ofString());
            awaitOwner(barrier);
            try {
                data(request(second, "DELETE", definitionPath, null, null), 204);
            } finally {
                releaseOwner(barrier);
            }
            data(pending.get(20, TimeUnit.SECONDS), 404);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isZero();
            assertThat(count("idempotency_keys", "idempotency_key", deleteKey)).isZero();
        }
        assertThat(deadlocks()).isEqualTo(deadlocks);
    }

    @Test
    void updateDeleteAndPurgeWaitForLaunchAcceptanceAndSeeItsCompleteBusinessResult() throws Exception {
        long deadlocks = deadlocks();
        String createPath = "/api/benchmark/benchmarks";
        var created = data(request(apiPort, "POST", createPath, draft(basket), key()), 201);
        UUID definition = UUID.fromString(created.path("id").asText());
        String definitionPath = createPath + "/" + definition;
        String launchPath = definitionPath + "/runs";
        String launchKey = key();
        var completedBusinessWrite = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        IdempotencyRepository receiptTarget = AopTestUtils.getUltimateTargetObject(receipts);
        doAnswer(call -> {
            var receipt = call.<IdempotencyRecord>getArgument(0);
            if (launchKey.equals(receipt.getIdempotencyKey())) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                completedBusinessWrite.countDown();
                assertThat(commit.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        }).when(receiptTarget).completeOperation(any(), org.mockito.ArgumentMatchers.anyInt());

        try (var replica = startApiReplica()) {
            int second = port(replica);
            var pending = http.sendAsync(httpRequest(apiPort, "POST", launchPath,
                    Map.of("resourceVersion", 0, "basketVersion", 0), launchKey), HttpResponse.BodyHandlers.ofString());
            assertThat(completedBusinessWrite.await(15, TimeUnit.SECONDS)).isTrue();
            var update = http.sendAsync(httpRequest(second, "PUT", definitionPath,
                    Map.of("resourceVersion", 0, "config", draft(basket)), null), HttpResponse.BodyHandlers.ofString());
            var delete = http.sendAsync(httpRequest(second, "DELETE", definitionPath, null, null), HttpResponse.BodyHandlers.ofString());
            var purge = CompletableFuture.runAsync(() -> fixtureContext.getBean(RunCleanupTxService.class)
                    .purgeRunData(List.of(sources.getFirst()), Instant.now(), true, operator.getUsername()));
            try {
                awaitBlockedRequests(3);
                assertThat(count("benchmark_runs", "benchmark_id", definition)).isZero();
                assertThat(count("idempotency_keys", "idempotency_key", launchKey)).isZero();
            } finally {
                commit.countDown();
            }
            JsonNode accepted = data(pending.get(20, TimeUnit.SECONDS), 201);
            data(update.get(20, TimeUnit.SECONDS), 200);
            data(delete.get(20, TimeUnit.SECONDS), 409);
            purge.get(20, TimeUnit.SECONDS);
            UUID run = UUID.fromString(accepted.path("id").asText());
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(1);
            assertThat(count("benchmark_run_cases", "benchmark_run_id", run)).isEqualTo(2);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT availability_status FROM benchmark_run_cases WHERE benchmark_run_id=? AND source_run_uuid=?
                    """, String.class, run, sources.getFirst())).isEqualTo("UNAVAILABLE");
            assertReceipt(launchKey, "benchmark-run-launch", accepted);
            assertThat(data(request(second, "POST", launchPath, Map.of("resourceVersion", 0, "basketVersion", 0), launchKey), 201))
                    .isEqualTo(accepted);
        } finally {
            commit.countDown();
        }
        assertThat(deadlocks()).isEqualTo(deadlocks);
    }

    @Test
    void postgresDisconnectRollsBackLaunchAndLostHttpResponseReplaysUntilPruned() throws Exception {
        String createPath = "/api/benchmark/benchmarks";
        var created = data(request(apiPort, "POST", createPath, draft(basket), key()), 201);
        UUID definition = UUID.fromString(created.path("id").asText());
        String launchPath = createPath + "/" + definition + "/runs";
        Map<String, Object> launch = Map.of("resourceVersion", 0, "basketVersion", 0);
        var afterReservation = disconnectProbe();
        var beforeReceipt = disconnectProbe();
        IdempotencyRepository receiptTarget = AopTestUtils.getUltimateTargetObject(receipts);
        doAnswer(call -> {
            var receipt = call.<IdempotencyRecord>getArgument(0);
            boolean reserved = (boolean) call.callRealMethod();
            if (afterReservation.key().equals(receipt.getIdempotencyKey())) {
                assertThat(reserved).isTrue();
                pauseBeforeDisconnect(afterReservation);
            }
            return reserved;
        }).when(receiptTarget).reserveInCurrentTransaction(any());
        doAnswer(call -> {
            var receipt = call.<IdempotencyRecord>getArgument(0);
            if (beforeReceipt.key().equals(receipt.getIdempotencyKey())) {
                pauseBeforeDisconnect(beforeReceipt);
            }
            return call.callRealMethod();
        }).when(receiptTarget).completeOperation(any(), org.mockito.ArgumentMatchers.anyInt());

        try (var replica = startApiReplica()) {
            int second = port(replica);
            disconnectAndRetry(second, definition, launchPath, launch, afterReservation, 0);
            disconnectAndRetry(second, definition, launchPath, launch, beforeReceipt, 1);

            var loss = new LostResponse(key(), new CountDownLatch(1), new CountDownLatch(1));
            assertThat(LOST_RESPONSE.compareAndSet(null, loss)).isTrue();
            var cancelled = http.sendAsync(httpRequest(apiPort, "POST", launchPath, launch, loss.key()),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode stored;
            try {
                assertThat(loss.committed().await(15, TimeUnit.SECONDS)).isTrue();
                stored = objectMapper.readTree(jdbcTemplate.queryForObject("""
                        SELECT CAST(response_json AS TEXT) FROM idempotency_keys
                        WHERE idempotency_key=? AND completed_at IS NOT NULL
                        """, String.class, loss.key()));
                assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(3);
                assertThat(cancelled.cancel(true)).isTrue();
            } finally {
                LOST_RESPONSE.compareAndSet(loss, null);
                loss.release().countDown();
            }
            assertThat(data(request(second, "POST", launchPath, launch, loss.key()), 201)).isEqualTo(stored);
            assertReceipt(loss.key(), "benchmark-run-launch", stored);
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(3);

            jdbcTemplate.update("""
                    UPDATE idempotency_keys SET completed_at=CURRENT_TIMESTAMP - interval '24 hours 1 second'
                    WHERE idempotency_key=?
                    """, loss.key());
            var transaction = new TransactionTemplate(fixtureContext.getBean(PlatformTransactionManager.class));
            Instant cutoff = receipts.databaseNow().minus(Duration.ofHours(24));
            assertThat(transaction.<Integer>execute(ignored -> receipts.deleteCompletedBefore(cutoff, 1000))).isEqualTo(1);
            JsonNode newlyAccepted = data(request(second, "POST", launchPath, launch, loss.key()), 201);
            assertThat(newlyAccepted.path("id")).isNotEqualTo(stored.path("id"));
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(4);
            assertReceipt(loss.key(), "benchmark-run-launch", newlyAccepted);
        } finally {
            afterReservation.resume().countDown();
            beforeReceipt.resume().countDown();
        }
    }

    private record DisconnectProbe(String key, CountDownLatch reached, CountDownLatch resume,
                                   AtomicInteger backendPid) {}

    private DisconnectProbe disconnectProbe() {
        return new DisconnectProbe(key(), new CountDownLatch(1), new CountDownLatch(1), new AtomicInteger());
    }

    private void pauseBeforeDisconnect(DisconnectProbe probe) throws InterruptedException {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        probe.backendPid().set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
        probe.reached().countDown();
        assertThat(probe.resume().await(20, TimeUnit.SECONDS)).isTrue();
    }

    private void disconnectAndRetry(int second, UUID definition, String path, Map<String, Object> launch,
            DisconnectProbe probe, int acceptedCount) throws Exception {
        var pending = http.sendAsync(httpRequest(apiPort, "POST", path, launch, probe.key()),
                HttpResponse.BodyHandlers.ofString());
        try {
            assertThat(probe.reached().await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(acceptedCount);
            assertThat(count("idempotency_keys", "idempotency_key", probe.key())).isZero();
            int pid = probe.backendPid().get();
            assertThat(jdbcTemplate.queryForObject("SELECT pg_terminate_backend(?)", Boolean.class, pid)).isTrue();
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM pg_stat_activity WHERE pid=?", Integer.class, pid)).isZero());
        } finally {
            probe.resume().countDown();
        }
        data(pending.get(20, TimeUnit.SECONDS), 500);
        assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(acceptedCount);
        assertThat(count("idempotency_keys", "idempotency_key", probe.key())).isZero();
        JsonNode retried = data(request(second, "POST", path, launch, probe.key()), 201);
        assertThat(retried.path("cases")).hasSize(2);
        assertThat(count("benchmark_runs", "benchmark_id", definition)).isEqualTo(acceptedCount + 1);
        assertReceipt(probe.key(), "benchmark-run-launch", retried);
    }

    private record LostResponse(String key, CountDownLatch committed, CountDownLatch release) {}

    @TestConfiguration
    static class LostResponseConfiguration {
        @Bean
        Filter benchmarkLostResponseFilter() {
            return (request, response, chain) -> {
                var loss = LOST_RESPONSE.get();
                if (loss == null || !(request instanceof HttpServletRequest http)
                        || !loss.key().equals(http.getHeader("Idempotency-Key"))) {
                    chain.doFilter(request, response);
                    return;
                }
                var buffered = new ContentCachingResponseWrapper((HttpServletResponse) response);
                chain.doFilter(request, buffered);
                loss.committed().countDown();
                try {
                    if (!loss.release().await(20, TimeUnit.SECONDS)) {
                        throw new ServletException("Lost response barrier expired");
                    }
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new ServletException(stopped);
                }
                buffered.copyBodyToResponse();
            };
        }
    }

    private record Command(String path, Map<String, Object> body, String key, JsonNode accepted) {}
    private record Pause(CountDownLatch entered, CountDownLatch resume) {}

    private Pause pauseOwner() {
        return pauseOwner(1);
    }

    private Pause pauseOwner(int callers) {
        var barrier = new Pause(new CountDownLatch(callers), new CountDownLatch(1));
        assertThat(pause.compareAndSet(null, barrier)).isTrue();
        return barrier;
    }

    private void awaitOwner(Pause barrier) throws InterruptedException {
        assertThat(barrier.entered().await(15, TimeUnit.SECONDS)).isTrue();
    }

    private void releaseOwner(Pause barrier) {
        pause.compareAndSet(barrier, null);
        barrier.resume().countDown();
    }

    private User operator(String username) {
        return userRepository.save(User.builder().id(UUID.randomUUID()).username(username).displayName(username)
                .globalRole(GlobalRole.FLOW_CONFIGURATOR).role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR)).passwordHash(passwordEncoder.encode("benchmark-test-password"))
                .enabled(true).createdAt(Instant.now()).build());
    }

    private Map<String, Object> draft(UUID sourceBasket) {
        return Map.of("basketId", sourceBasket.toString(), "challengerFlow", flow, "gateMode", "AUTOMATIC",
                "judgeModel", "judge-model", "language", "en", "env", Map.of("SECRET", "test-value"));
    }

    private ConfigurableApplicationContext startApiReplica() {
        var replicaModels = mock(RunModelResolutionService.class);
        when(replicaModels.loadModels(anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(new AcpModelInfo("judge-model", "Judge model", ""));
        });
        return StandaloneTestEnvironment.application(ApiApplication.class)
                .initializers(application -> application.addBeanFactoryPostProcessor(beans -> {
                    var definition = BeanDefinitionBuilder.genericBeanDefinition(RunModelResolutionService.class,
                            () -> replicaModels).getBeanDefinition();
                    definition.setPrimary(true);
                    ((BeanDefinitionRegistry) beans).registerBeanDefinition("benchmarkReceiptModels", definition);
                }))
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                        "--spring.datasource.username=" + DATABASE.getUsername(),
                        "--spring.datasource.password=" + DATABASE.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false", "--hgsdlc.application.role=api");
    }

    private int port(ConfigurableApplicationContext replica) {
        return ((WebServerApplicationContext) replica).getWebServer().getPort();
    }

    private JsonNode concurrent(int second, String path, Map<String, Object> body, String key) throws Exception {
        var firstRequest = httpRequest(apiPort, "POST", path, body, key);
        var secondRequest = httpRequest(second, "POST", path, body, key);
        HttpPair pending;
        if (path.endsWith("/runs")) {
            Pause barrier = pauseOwner(2);
            pending = sendBoth(firstRequest, secondRequest);
            try {
                awaitOwner(barrier);
            } finally {
                releaseOwner(barrier);
            }
        } else {
            pending = blockedShortCommands(firstRequest, secondRequest);
        }
        JsonNode accepted = data(pending.first().get(20, TimeUnit.SECONDS), 201);
        assertThat(data(pending.second().get(20, TimeUnit.SECONDS), 201)).isEqualTo(accepted);
        return accepted;
    }

    private record HttpPair(CompletableFuture<HttpResponse<String>> first,
                            CompletableFuture<HttpResponse<String>> second) {}

    private HttpPair sendBoth(HttpRequest first, HttpRequest second) {
        return new HttpPair(http.sendAsync(first, HttpResponse.BodyHandlers.ofString()),
                http.sendAsync(second, HttpResponse.BodyHandlers.ofString()));
    }

    private HttpPair blockedShortCommands(HttpRequest first, HttpRequest second) {
        var transaction = new TransactionTemplate(fixtureContext.getBean(PlatformTransactionManager.class));
        return transaction.execute(status -> {
            jdbcTemplate.queryForObject("SELECT id FROM projects WHERE id=? FOR UPDATE", UUID.class, project);
            var pending = sendBoth(first, second);
            awaitBlockedRequests(2);
            return pending;
        });
    }

    private void awaitBlockedRequests(int count) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            jdbcTemplate.execute("SELECT pg_stat_clear_snapshot()");
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM pg_stat_activity
                    WHERE datname=current_database() AND wait_event_type='Lock'
                    """, Integer.class)).isGreaterThanOrEqualTo(count);
        });
    }

    private long deadlocks() {
        jdbcTemplate.execute("SELECT pg_stat_clear_snapshot()");
        return jdbcTemplate.queryForObject("SELECT deadlocks FROM pg_stat_database WHERE datname=current_database()", Long.class);
    }

    private HttpResponse<String> request(int port, String method, String path, Map<String, Object> body, String key) throws Exception {
        return http.send(httpRequest(port, method, path, body, key), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest httpRequest(int port, String method, String path, Map<String, Object> body, String key) throws IOException {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        if (key != null) builder.header("Idempotency-Key", key);
        return builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
    }

    private JsonNode data(HttpResponse<String> response, int status) throws IOException {
        assertThat(response.statusCode()).as("%s %s\n%s", response.request().method(), response.uri(), response.body()).isEqualTo(status);
        return status == 204 || status >= 400 ? objectMapper.createObjectNode() : objectMapper.readTree(response.body()).path("data");
    }

    private String key() {
        return UUID.randomUUID().toString();
    }

    private int count(String table, String column, Object value) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + "=?", Integer.class, value);
    }

    private void assertReceipt(String key, String scope, JsonNode response) throws IOException {
        var receipt = jdbcTemplate.queryForMap("""
                SELECT actor_user_id,response_status,completed_at,response_json FROM idempotency_keys
                WHERE idempotency_key=? AND scope=?
                """, key, scope);
        assertThat(receipt).containsEntry("actor_user_id", operator.getId()).containsEntry("response_status", 201);
        assertThat(receipt.get("completed_at")).isNotNull();
        assertThat(objectMapper.readTree(receipt.get("response_json").toString())).isEqualTo(response);
    }

    private void rejectReceiptCompletion(String key) {
        jdbcTemplate.execute("""
                ALTER TABLE idempotency_keys ADD CONSTRAINT test_benchmark_receipt_completion
                CHECK (idempotency_key <> '%s' OR completed_at IS NULL)
                """.formatted(key));
    }

    private void restoreReceiptCompletion() {
        jdbcTemplate.execute("ALTER TABLE idempotency_keys DROP CONSTRAINT test_benchmark_receipt_completion");
    }
}
