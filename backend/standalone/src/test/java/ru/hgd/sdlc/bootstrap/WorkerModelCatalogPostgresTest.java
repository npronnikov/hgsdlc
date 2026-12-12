package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationMapper;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.application.execution.model.ExecutionModelProfile;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Outcome;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.test.worker-fixture=foundation",
        "hgsdlc.worker.model-catalog.enabled=true", "hgsdlc.worker.execution-profile-key=local"
})
class WorkerModelCatalogPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String MANIFEST = """
            {"schema_version":1,"profiles":{"local":{"profile_revision":"1","credential_scopes":[
            {"coding_agent":"qwen","credential_scope":"default","credential_scope_revision":"1"},
            {"coding_agent":"qwen","credential_scope":"partner","credential_scope_revision":"1"}
            ]}}}
            """;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log",
                () -> "classpath:db/changelog/test-worker-model-catalog-schema.yaml");
    }

    @SpyBean
    AcpProcessLauncher launcher;

    @Autowired
    WorkerModelCatalogStore store;

    @Autowired
    WorkerRegistryRepository registry;

    @Autowired
    RunLifecycleService runLifecycle;

    @Autowired
    RunCreationMapper creationMapper;

    @BeforeEach
    void loadManifest() {
        jdbcTemplate.update("DELETE FROM agent_model_catalog");
        jdbcTemplate.update("""
                INSERT INTO system_settings(setting_key, setting_value, updated_at, updated_by)
                VALUES ('_internal.execution_profiles', ?, CURRENT_TIMESTAMP, 'test')
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = excluded.setting_value
                """, MANIFEST);
        advanceSettingsRevision();
    }

    @Test
    void concurrentColdApiReadersQueueOneRefreshWithoutStartingAnAgent() throws Exception {
        String token = loginFresh("admin", "admin");
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> awaitColdCatalog(go, token));
            var b = executor.submit(() -> awaitColdCatalog(go, token));
            go.countDown();
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        }

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT cast(refresh_json AS jsonb)->>'state' FROM agent_model_catalog
                """, String.class)).isEqualTo("PENDING");
        verifyNoInteractions(launcher);
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void standaloneWorkerDiscoversForPublicApiPreflightAndLaunchWithoutApiAgent() throws Exception {
        Path peer = Files.createDirectory(tempDir.resolve("catalog-peer"));
        settingsService.updateRuntimeAgentLaunchCommand("qwen", AcpShellFixture.command(peer, "normal"), "test");
        jdbcTemplate.update("""
                INSERT INTO system_settings(setting_key, setting_value, updated_at, updated_by)
                VALUES ('runtime.worker.queue-poll-interval', '1h', CURRENT_TIMESTAMP, 'test')
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = excluded.setting_value
                """);
        var remote = initGitRemoteRepoOnce().toUri().toString();
        var project = createProject(remote);
        var flow = createModelFlow("shared-model-flow");
        String token = loginFresh("admin", "admin");
        String request = objectMapper.writeValueAsString(Map.of("flow_canonical_name", flow.getCanonicalName(),
                "project_id", project.getId()));
        mockMvc.perform(post("/api/runs/model-preflight").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isServiceUnavailable());

        try (var worker = startStandaloneDiscoveryWorker()) {
            await().atMost(Duration.ofSeconds(15)).until(() -> Long.valueOf(1).equals(
                    jdbcTemplate.queryForObject("SELECT catalog_revision FROM agent_model_catalog", Long.class)));
            mockMvc.perform(post("/api/runs/model-preflight").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(request))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.selected_model").value("fixture-model"))
                    .andExpect(jsonPath("$.data.catalog.profile_revision").value("1"))
                    .andExpect(jsonPath("$.data.catalog.catalog_revision").value(1));
            String workerId = worker.getBean(ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession.class)
                    .identity().workerId();
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT cast(snapshot_json AS jsonb)->>'source_worker_id' FROM agent_model_catalog
                    """, String.class)).isEqualTo(workerId);
            var run = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Verify shared catalog launch");
            assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id = ?", String.class, run))
                    .isEqualTo(workerId);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT cast(model_resolution_json AS jsonb)->'catalog'->>'catalog_revision'
                    FROM runs WHERE id = ?
                    """, String.class, run)).isEqualTo("1");
            assertThat(Files.readAllLines(peer.resolve("requests.jsonl")).stream()
                    .filter(line -> line.contains("\"method\":\"initialize\""))).hasSize(1);
            verifyNoInteractions(launcher);
        } finally {
            AcpShellFixture.cleanup(peer);
        }
    }

    @Test
    void supersededLeaseAndSettingsCannotOverwriteNewCatalogAndScopesStaySeparate() {
        var scopeA = selection("default");
        var scopeB = selection("partner");
        assertThat(scopeA.profile().key()).isNotEqualTo(scopeB.profile().key());
        assertThat(store.readOrRequest(scopeA)).isEmpty();
        assertThat(store.readOrRequest(scopeB)).isEmpty();
        var worker = readyWorker(scopeA);
        var heartbeat = Duration.ofMinutes(2);
        var original = store.claim(scopeA, worker, heartbeat).orElseThrow();
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET refresh_json = jsonb_set(cast(refresh_json AS jsonb),
                  '{lease_until}', to_jsonb('2000-01-01T00:00:00Z'::text))::text WHERE profile_key = ?
                """, scopeA.profile().key());
        var replacement = store.claim(scopeA, worker, heartbeat).orElseThrow();
        assertThat(replacement.attemptId()).isNotEqualTo(original.attemptId());
        var current = List.of(new AcpModelInfo("current", "Current", null));
        assertThat(store.finish(replacement, Outcome.PUBLISH, current, heartbeat)).isTrue();
        assertThat(store.finish(original, Outcome.PUBLISH,
                List.of(new AcpModelInfo("late", "Late", null)), heartbeat)).isFalse();
        assertThat(store.readOrRequest(scopeA).orElseThrow().models()).isEqualTo(current);

        var unrelatedScopeClaim = store.claim(scopeB, worker, heartbeat).orElseThrow();
        advanceSettingsRevision();
        assertThat(store.finish(unrelatedScopeClaim, Outcome.PUBLISH, current, heartbeat)).isFalse();
        assertThat(store.readOrRequest(selection("partner"))).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT catalog_revision FROM agent_model_catalog WHERE profile_key = ?",
                Long.class, scopeA.profile().key())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT catalog_revision FROM agent_model_catalog WHERE profile_key = ?",
                Long.class, scopeB.profile().key())).isZero();
    }

    @Test
    void failedOrBusyProbeDoesNotMakeAnExpiredSnapshotUsable() {
        var profile = selection("default");
        assertThat(store.readOrRequest(profile)).isEmpty();
        var heartbeat = Duration.ofMinutes(2);
        var worker = readyWorker(profile);
        var successful = store.claim(profile, worker, heartbeat).orElseThrow();
        assertThat(store.finish(successful, Outcome.PUBLISH,
                List.of(new AcpModelInfo("model", "Model", null)), heartbeat)).isTrue();
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET snapshot_json = jsonb_set(cast(snapshot_json AS jsonb),
                  '{valid_until}', to_jsonb('2000-01-01T00:00:00Z'::text))::text WHERE profile_key = ?
                """, profile.profile().key());
        assertThat(store.readOrRequest(profile)).isEmpty();
        var busy = store.claim(profile, worker, heartbeat).orElseThrow();
        assertThat(store.finish(busy, Outcome.BUSY, List.of(), heartbeat)).isTrue();
        var fails = store.claim(profile, worker, heartbeat).orElseThrow();
        assertThat(store.finish(fails, Outcome.FAILED, List.of(), heartbeat)).isTrue();
        assertThat(store.readOrRequest(profile)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT cast(refresh_json AS jsonb)->>'state' FROM agent_model_catalog WHERE profile_key = ?
                """, String.class, profile.profile().key())).isEqualTo("FAILED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT cast(snapshot_json AS jsonb)->'models'->0->>'model_id'
                FROM agent_model_catalog WHERE profile_key = ?
                """, String.class, profile.profile().key())).isEqualTo("model");
    }

    @Test
    void independentApisShareRefreshAndRejectStaleCatalogConfirmationOnCreate() throws Exception {
        var remote = initGitRemoteRepoOnce().toUri().toString();
        var project = createProject(remote);
        var flow = createModelFlow("replica-model-flow");
        String token = loginFresh("admin", "admin");
        String request = objectMapper.writeValueAsString(Map.of("flow_canonical_name", flow.getCanonicalName(),
                "project_id", project.getId()));
        var ready = selection("default");
        var worker = readyWorker(ready);
        try (var replica = startApiReplica(); var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var first = executor.submit(() -> {
                start.await();
                return preflight(token, request);
            });
            var second = executor.submit(() -> {
                start.await();
                return callReplica(replica, token, "/api/runs/model-preflight", request, null);
            });
            start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS).getStatus()).isEqualTo(503);
            assertThat(second.get(15, TimeUnit.SECONDS).statusCode()).isEqualTo(503);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Integer.class))
                    .isEqualTo(1);

            publishCatalog(ready, worker);
            var firstWarm = preflight(token, request);
            var secondWarm = callReplica(replica, token, "/api/runs/model-preflight", request, null);
            assertThat(firstWarm.getStatus()).isEqualTo(200);
            assertThat(secondWarm.statusCode()).isEqualTo(200);
            var catalog = objectMapper.readTree(firstWarm.getContentAsString()).at("/data/catalog");
            assertThat(catalog).isEqualTo(objectMapper.readTree(secondWarm.body()).at("/data/catalog"));
            assertThat(catalog.path("schema_version").asInt()).isEqualTo(1);

            expireSnapshot();
            assertThat(preflight(token, request).getStatus()).isEqualTo(503);
            publishCatalog(ready, worker);

            var launch = new LinkedHashMap<String, Object>();
            launch.put("flow_canonical_name", flow.getCanonicalName());
            launch.put("project_id", project.getId());
            launch.put("feature_request", "Confirm common model catalog");
            launch.put("publish_mode", "local");
            launch.put("ai_session_mode", "isolated_attempt_sessions");
            launch.put("run_model", "fixture-model");
            launch.put("model_catalog_confirmation", catalog);
            var key = UUID.randomUUID().toString();
            var stale = callReplica(replica, token, "/api/runs", objectMapper.writeValueAsString(launch), key);
            assertThat(stale.statusCode()).isEqualTo(409);
            assertThat(objectMapper.readTree(stale.body()).at("/error/code").asText())
                    .isEqualTo("RUN_MODEL_CONFIRMATION_STALE");
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM runs WHERE project_id = ?",
                    Integer.class, project.getId())).isZero();

            var refreshed = preflight(token, request);
            assertThat(refreshed.getStatus()).isEqualTo(200);
            var currentCatalog = objectMapper.readTree(refreshed.getContentAsString()).at("/data/catalog");
            assertThat(currentCatalog.path("catalog_revision").asLong()).isEqualTo(2);
            launch.put("model_catalog_confirmation", Map.of(
                    "schema_version", 2, "profile_key", currentCatalog.path("profile_key").asText(),
                    "catalog_revision", 2));
            assertThat(callReplica(replica, token, "/api/runs", objectMapper.writeValueAsString(launch), key)
                    .statusCode()).isEqualTo(400);
            launch.put("model_catalog_confirmation", Map.of(
                    "schema_version", 1, "profile_key", "v1:" + "0".repeat(64), "catalog_revision", 2));
            assertThat(callReplica(replica, token, "/api/runs", objectMapper.writeValueAsString(launch), key)
                    .statusCode()).isEqualTo(409);

            launch.put("model_catalog_confirmation", currentCatalog);
            launch.put("confirm_model_replacements", true);
            launch.put("confirmed_model_replacements", List.of(Map.of("node_id", "ai", "configured_model",
                    "removed-model", "effective_model", "fixture-model")));
            assertThat(callReplica(replica, token, "/api/runs", objectMapper.writeValueAsString(launch), key)
                    .statusCode()).isEqualTo(409);
            launch.remove("confirm_model_replacements");
            launch.remove("confirmed_model_replacements");
            String confirmedLaunch = objectMapper.writeValueAsString(launch);
            var created = callReplica(replica, token, "/api/runs", confirmedLaunch, key);
            assertThat(created.statusCode()).isEqualTo(201);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT cast(model_resolution_json AS jsonb)->'catalog'->>'catalog_revision'
                    FROM runs WHERE project_id = ?
                    """, String.class, project.getId())).isEqualTo("2");

            expireSnapshot();
            assertThat(preflight(token, request).getStatus()).isEqualTo(503);
            publishCatalog(ready, worker);
            var replay = callReplica(replica, token, "/api/runs", confirmedLaunch, key);
            assertThat(replay.statusCode()).isEqualTo(201);
            assertThat(objectMapper.readTree(replay.body()).at("/data/run_id"))
                    .isEqualTo(objectMapper.readTree(created.body()).at("/data/run_id"));
            verifyNoInteractions(launcher, replica.getBean(AcpProcessLauncher.class));
        }
    }

    @Test
    void preparedRunCannotCommitAfterTheConfirmedCatalogWasReplaced() {
        var project = createProject("https://example.com/catalog-fence.git");
        var flow = createModelFlow("catalog-fence-flow");
        var selection = selection("default");
        var worker = readyWorker(selection);
        assertThat(store.readOrRequest(selection)).isEmpty();
        publishCatalog(selection, worker);
        var request = objectMapper.convertValue(Map.of(
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Check durable catalog confirmation",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "model_catalog_confirmation", Map.of("schema_version", 1,
                        "profile_key", selection.profile().key(), "catalog_revision", 1)), RunCreateRequest.class);
        var command = creationMapper.toCreateRunCommand(request, project.getId(), RunLaunchSource.RUN_CONSOLE);
        var admin = userRepository.findByUsername("admin").orElseThrow();

        try (var prepared = runLifecycle.prepareRun(command, admin)) {
            expireSnapshot();
            assertThat(store.readOrRequest(selection)).isEmpty();
            publishCatalog(selection, worker);
            assertThatThrownBy(prepared::persist).isInstanceOfSatisfying(RunModelException.class,
                    failure -> assertThat(failure.getErrorCode()).isEqualTo("RUN_MODEL_CONFIRMATION_STALE"));
            assertThat(runRepository.findById(prepared.runId())).isEmpty();
        }
        verifyNoInteractions(launcher);
    }

    private void expireSnapshot() {
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET snapshot_json = jsonb_set(cast(snapshot_json AS jsonb),
                  '{valid_until}', to_jsonb('2000-01-01T00:00:00Z'::text))::text
                """);
    }

    private MockHttpServletResponse preflight(String token, String request) throws Exception {
        return mockMvc.perform(post("/api/runs/model-preflight").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(request)).andReturn().getResponse();
    }

    private HttpResponse<String> callReplica(ConfigurableApplicationContext replica, String token, String path,
            String body, String idempotencyKey) throws Exception {
        int port = ((WebServerApplicationContext) replica).getWebServer().getPort();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(body));
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private void publishCatalog(Selection selection, Identity worker) {
        var heartbeat = Duration.ofMinutes(2);
        var claim = store.claim(selection, worker, heartbeat).orElseThrow();
        assertThat(store.finish(claim, Outcome.PUBLISH,
                List.of(new AcpModelInfo("fixture-model", "Fixture", null)), heartbeat)).isTrue();
    }

    private ConfigurableApplicationContext startApiReplica() {
        return new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                .initializers(context -> context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object bean, String beanName) {
                        return bean instanceof AcpProcessLauncher ? spy(bean) : bean;
                    }
                }))
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                        "--hgsdlc.application.role=api", "--hgsdlc.test.worker-fixture=foundation",
                        "--hgsdlc.worker.execution-profile-key=local", "--hgsdlc.worker.model-catalog.enabled=true");
    }

    private FlowVersion createModelFlow(String id) {
        return createPublishedFlow(id, """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Shared discovery
                status: published
                start_node_id: ai
                failure_node_id: complete
                nodes:
                  - id: ai
                    title: Run with the selected model
                    type: ai
                    instruction: Prepare the change.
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
                """.formatted(id, id), "ai", "qwen");
    }

    private Selection selection(String scope) {
        long revision = jdbcTemplate.queryForObject("""
                SELECT cast(setting_value AS BIGINT) FROM system_settings WHERE setting_key = '_internal.settings_revision'
                """, Long.class);
        return new Selection(new ExecutionModelProfile("qwen", "local", "1", scope, "1"), revision);
    }

    private void advanceSettingsRevision() {
        jdbcTemplate.update("""
                UPDATE system_settings SET setting_value = cast(cast(setting_value AS BIGINT) + 1 AS TEXT),
                  updated_at = CURRENT_TIMESTAMP WHERE setting_key = '_internal.settings_revision'
                """);
    }

    private Identity readyWorker(Selection selection) {
        var worker = new Identity("fixture-" + UUID.randomUUID(), UUID.randomUUID());
        assertThat(registry.insertStarting(new Registration(worker, URI.create("http://127.0.0.1:1"),
                tempDir.toString(), selection.profile().executionProfileKey(), 3))).isTrue();
        assertThat(registry.recordSettingsApplied(worker, selection.settingsRevision(), 3)).isTrue();
        assertThat(registry.markReady(worker, selection.settingsRevision())).isTrue();
        return worker;
    }

    private ConfigurableApplicationContext startStandaloneDiscoveryWorker() throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("discovery-worker"));
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        return new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                .run("--server.address=127.0.0.1", "--server.port=" + port,
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                        "--hgsdlc.application.role=standalone", "--hgsdlc.test.worker-fixture=foundation",
                        "--hgsdlc.worker.id=model-catalog-worker", "--hgsdlc.worker.execution-profile-key=local",
                        "--hgsdlc.worker.model-catalog.enabled=true", "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port,
                        "--hgsdlc.worker.workspace-root=" + root, "--hgsdlc.worker.workspace-volume-id=" + volume);
    }

    private Void awaitColdCatalog(CountDownLatch go, String token) throws Exception {
        go.await();
        mockMvc.perform(get("/api/settings/coding-agent/models").param("coding_agent", "qwen")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable());
        return null;
    }
}
