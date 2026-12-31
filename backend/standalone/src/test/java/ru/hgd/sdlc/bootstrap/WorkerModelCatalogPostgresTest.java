package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.LinuxSubreaperProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController.RunCreateRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationMapper;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Outcome;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.RefreshReason;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.support.AcpShellFixture;
import ru.hgd.sdlc.support.TestModelGateway;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.worker.execution-profile-key=local"
})
class WorkerModelCatalogPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    WorkerModelCatalogStore store;

    @Autowired
    CodingAgentModelCatalogPort sharedCatalog;

    @Autowired
    WorkerRegistryRepository registry;

    @Autowired
    RunCreationPreparation runPreparation;

    @Autowired
    RunCreationMapper creationMapper;

    @BeforeEach
    void resetCatalog() {
        jdbcTemplate.update("DELETE FROM agent_model_catalog");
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
        assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
    }

    @Test
    void unknownAgentsAreRejectedBeforeAnySharedCatalogRowOrDiscovery() throws Exception {
        String token = loginFresh("admin", "admin");
        for (String unknown : List.of("probe-1", "claude;rm -rf", "qwen2", "no-such-agent")) {
            mockMvc.perform(get("/api/settings/coding-agent/models").param("coding_agent", unknown)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.message", org.hamcrest.Matchers.containsString("coding_agent")));
        }
        // Bypass HTTP validation: the current selection contract still rejects arbitrary keys.
        for (int i = 1; i <= 60; i++) {
            String unknown = "probe-" + i;
            assertThatThrownBy(() -> sharedCatalog.loadSharedSnapshot(unknown))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("Unsupported coding agent");
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Long.class)).isZero();
        assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
    }

    @Test
    void normalizedAgentAndOtherProfilesShareOneRowPerSupportedAgentEvenAfterExpiry() throws Exception {
        var selected = selection("default");
        var worker = readyWorker(selected);
        String token = loginFresh("admin", "admin");
        publishCatalog(selected, worker);
        for (String agent : List.of("qwen", "Qwen", " qwen ")) {
            mockMvc.perform(get("/api/settings/coding-agent/models").param("coding_agent", agent)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.models[0].model_id").value("fixture-model"));
        }
        assertThat(jdbcTemplate.queryForList("SELECT profile_key FROM agent_model_catalog", String.class))
                .containsExactly("agent:qwen");
        assertThat(store.readOrRequest(selected).checkId()).isEmpty();
        for (String codingAgent : CodingAgents.SUPPORTED) {
            var current = new Selection(codingAgent, selected.executionProfileKey(), selected.settingsRevision());
            if (!codingAgent.equals(selected.codingAgent())) {
                publishCatalog(current, worker);
            }
            for (int profile = 1; profile <= 60; profile++) {
                assertThat(store.readOrRequest(new Selection(codingAgent, "profile-" + profile, selected.settingsRevision()))
                        .snapshot()).isPresent();
            }
        }
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Long.class))
                .isEqualTo((long) CodingAgents.SUPPORTED.size());

        expireSnapshot();
        for (String codingAgent : CodingAgents.SUPPORTED) {
            var current = new Selection(codingAgent, selected.executionProfileKey(), selected.settingsRevision());
            UUID pending = store.readOrRequest(current).checkId().orElseThrow();
            assertThat(store.readOrRequest(new Selection(codingAgent, "other-profile", selected.settingsRevision())).checkId())
                    .contains(pending);
        }
        assertThat(jdbcTemplate.queryForList("SELECT profile_key FROM agent_model_catalog", String.class))
                .containsExactlyInAnyOrderElementsOf(CodingAgents.SUPPORTED.stream().map(agent -> "agent:" + agent).toList());
        assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
    }

    @Test
    void manualRefreshAfterWorkerRestartPublishesNewModelsWithoutRuntimeChanges() {
        var selected = selection("default");
        var worker = readyWorker(selected);
        publishCatalog(selected, worker);
        var first = store.readOrRequest(selected).snapshot().orElseThrow();
        Instant observed = catalogInstant(selected, "observed_at");
        Duration lifetime = Duration.between(observed, catalogInstant(selected, "valid_until"));
        assertThat(lifetime).isPositive();

        var heartbeat = Duration.ofMinutes(2);
        var check = store.requestCheck(selected, RefreshReason.MANUAL, heartbeat).orElseThrow();
        var claim = store.claim(selected, worker, heartbeat, check.checkId()).orElseThrow();
        assertThat(store.readOrRequest(selected).snapshot()).contains(first);
        assertThat(store.requestCheck(selected, RefreshReason.MANUAL, heartbeat).orElseThrow().checkId())
                .isEqualTo(check.checkId());
        assertThat(store.claim(selected, worker, heartbeat, check.checkId())).isEmpty();
        var models = List.of(new AcpModelInfo("replacement", "Replacement", null));
        assertThat(store.finish(claim, Outcome.PUBLISH, models, heartbeat)).isTrue();
        var next = store.readOrRequest(selected).snapshot().orElseThrow();
        assertThat(next.catalogRevision()).isEqualTo(first.catalogRevision() + 1);
        assertThat(store.publishedRevision(selected.codingAgent())).isEqualTo(next.catalogRevision());
        assertThat(next.models()).containsExactlyElementsOf(models);
        assertThat(selection("default").settingsRevision()).isEqualTo(selected.settingsRevision());
        assertThat(store.readOrRequest(selected).checkId()).isEmpty();
        Instant refreshed = catalogInstant(selected, "observed_at");
        assertThat(refreshed).isAfter(observed);
        assertThat(Duration.between(refreshed, catalogInstant(selected, "valid_until"))).isEqualTo(lifetime);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACP_SESSION_FAILED", "NO_MODELS"})
    void unsuccessfulManualCheckKeepsFreshSnapshotAndCooldownBlocksExpiredRead(String failureCode) {
        var selected = selection("default");
        var worker = readyWorker(selected);
        publishCatalog(selected, worker);
        var first = store.readOrRequest(selected).snapshot().orElseThrow();
        var heartbeat = Duration.ofMinutes(2);
        var check = store.requestCheck(selected, RefreshReason.MANUAL, heartbeat).orElseThrow();
        var claim = store.claim(selected, worker, heartbeat, check.checkId()).orElseThrow();
        assertThat(store.finish(claim, Outcome.FAILED, List.of(), heartbeat, failureCode)).isTrue();
        assertThat(store.checkStatus(selected, check.checkId(), heartbeat).state()).isEqualTo(CheckState.FAILED);
        assertThat(store.checkStatus(selected, check.checkId(), heartbeat).errorCode()).isEqualTo(failureCode);
        assertThat(store.readOrRequest(selected).snapshot()).contains(first);
        assertThat(store.readOrRequest(selected).checkId()).isEmpty();

        expireSnapshot();
        var blocked = store.readOrRequest(selected);
        assertThat(blocked.snapshot()).isEmpty();
        assertThat(blocked.checkId()).isEmpty();
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET refresh_json = jsonb_set(cast(refresh_json AS jsonb),
                  '{retry_at}', to_jsonb('2000-01-01T00:00:00Z'::text))::text WHERE profile_key = ?
                """, selected.catalogKey());
        var retry = store.readOrRequest(selected).checkId().orElseThrow();
        assertThat(retry).isNotEqualTo(check.checkId());
        assertThat(store.readOrRequest(selected).checkId()).contains(retry);
    }

    @Test
    void abandonedProbeFailsAtItsDeadlineAndLateCompletionCannotPublish() throws Exception {
        var selected = selection("default");
        var worker = readyWorker(selected);
        var heartbeat = Duration.ofMinutes(2);
        var first = store.readOrRequest(selected).checkId().orElseThrow();
        var abandoned = store.claim(selected, worker, heartbeat, first).orElseThrow();
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET refresh_json = jsonb_set(cast(refresh_json AS jsonb),
                  '{deadline_at}', to_jsonb('2000-01-01T00:00:00Z'::text))::text WHERE profile_key = ?
                """, selected.catalogKey());
        assertThat(store.checkStatus(selected, first, heartbeat).state()).isEqualTo(CheckState.FAILED);
        assertThat(store.checkStatus(selected, first, heartbeat).errorCode()).isEqualTo("DEADLINE_EXPIRED");
        assertThat(store.claim(selected, worker, heartbeat, first)).isEmpty();
        assertThat(store.finish(abandoned, Outcome.PUBLISH,
                List.of(new AcpModelInfo("late", "Late", null)), heartbeat)).isFalse();
        String token = loginFresh("admin", "admin");
        mockMvc.perform(get("/api/settings/coding-agent/models").param("coding_agent", "qwen")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE"));
        assertThat(store.readOrRequest(selected).snapshot()).isEmpty();
        assertThat(store.readOrRequest(selected).checkId()).isEmpty();
        assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
    }

    @Test
    @EnabledIf("hasProcessSupervisor")
    void codexOnlyWorkerIsReadyBeforeSelectionAndSurvivesMissingQwenCheck() throws Exception {
        jdbcTemplate.update("DELETE FROM run_workers WHERE worker_id LIKE 'fixture-%' AND worker_id NOT IN "
                + "(SELECT worker_id FROM runs WHERE worker_id IS NOT NULL)");
        var credentials = Files.createDirectory(tempDir.resolve("codex-only"));
        Files.writeString(credentials.resolve("key"), UUID.randomUUID().toString());
        try (var gateway = TestModelGateway.start(credentials, List.of("fixture-model"))) {
            var file = Files.writeString(credentials.resolve("profile.yaml"), """
                    codex:
                      connection:
                        baseUrl: %s/v1
                        apiKeyFile: key
                        defaultModel: fixture-model
                        caFile: ca.pem
                    """.formatted(gateway.baseUrl()));
            verifyCodexOnlyWorker(tempDir, credentials, file);
        }
    }

    private void verifyCodexOnlyWorker(Path tempDir, Path credentials, Path file) throws Exception {
        var peer = Files.createDirectory(tempDir.resolve("profile-peer"));
        var cli = Files.writeString(peer.resolve("codex-acp"), """
                #!/bin/bash
                [[ "$CODEX_API_KEY" == "$(<%s)" ]] || exit 3
                %s
                """.formatted(credentials.resolve("key"), AcpShellFixture.command(peer, "normal", "fixture-model[none]")));
        assertThat(cli.toFile().setExecutable(true)).isTrue();
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key = 'runtime.coding_agent'");
        assertThat(settingsService.getRuntimeSettings().codingAgent()).isEqualTo("qwen");
        try (var node = startDiscoveryWorker(ApplicationRole.WORKER, file)) {
            var context = node.context();
            var identity = context.getBean(WorkerRegistrationSession.class).identity();
            assertReady(identity);
            assertThat(Files.exists(peer.resolve("requests.jsonl"))).isFalse();
            var heartbeat = Duration.ofMinutes(2);
            var active = selection("default");
            assertThat(awaitCheck(context, active, heartbeat)).isEqualTo(CheckState.FAILED);
            assertReady(identity);
            String token = loginFresh("admin", "admin");
            mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("coding_agent", "codex",
                                    "agent_launch_command", cli.toString()))))
                    .andExpect(status().isOk());
            context.getBean(WorkerSettingsApplier.class).refresh();
            var selected = new Selection("codex", "local", selection("default").settingsRevision());
            assertThat(awaitCheck(context, selected, heartbeat)).isEqualTo(CheckState.SUCCEEDED);
            assertThat(store.readOrRequest(selected).snapshot().orElseThrow().models())
                    .extracting(AcpModelInfo::modelId).containsExactly("fixture-model[none]");
            assertThat(context.getBean(WorkerRegistrationSession.class).identity()).isEqualTo(identity);
            assertReady(identity);
        }
    }

    private void assertReady(Identity identity) {
        assertThat(registry.findRoutes()).anyMatch(route -> route.identity().equals(identity)
                && route.state() == WorkerRegistryRepository.State.READY);
    }

    private CheckState awaitCheck(ConfigurableApplicationContext worker, Selection selected, Duration heartbeat) throws InterruptedException {
        var check = store.requestCheck(selected, RefreshReason.MANUAL, heartbeat).orElseThrow();
        var deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (System.nanoTime() < deadline) {
            worker.getBean(WorkerModelCatalogRefresh.class).refresh(selected, check.checkId());
            var state = store.checkStatus(selected, check.checkId(), heartbeat).state();
            if (state == CheckState.SUCCEEDED || state == CheckState.FAILED) return state;
            Thread.sleep(100);
        }
        throw new AssertionError("Worker check did not complete: " + store.checkStatus(selected, check.checkId(), heartbeat).state());
    }

    @Test
    @EnabledIf("hasProcessSupervisor")
    void firstPreflightAfterExpiryRefreshesOnTheRemoteWorker() throws Exception {
        Path peer = Files.createDirectory(tempDir.resolve("catalog-peer"));
        var bridge = Files.writeString(peer.resolve("qwen"), "#!/bin/bash\n" + AcpShellFixture.command(peer, "normal") + "\n");
        assertThat(bridge.toFile().setExecutable(true)).isTrue();
        settingsService.updateRuntimeAgentLaunchCommand("qwen", bridge.toString(), "test");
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
        var credentials = Files.createDirectory(tempDir.resolve("catalog-profile"));
        try (var gateway = TestModelGateway.start(credentials, List.of("fixture-model"));
                var node = startDiscoveryWorker(ApplicationRole.WORKER,
                        StandaloneTestEnvironment.workerProfile(credentials, gateway.baseUrl(), "ca.pem"))) {
            var worker = node.context();
            mockMvc.perform(post("/api/runs/model-preflight").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(request))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.selected_model").value("fixture-model"))
                    .andExpect(jsonPath("$.data.catalog.profile_revision").value("0"))
                    .andExpect(jsonPath("$.data.catalog.catalog_revision").value(1));
            String workerId = worker.getBean(ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession.class)
                    .identity().workerId();
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT cast(snapshot_json AS jsonb)->>'source_worker_id' FROM agent_model_catalog
                    """, String.class)).isEqualTo(workerId);
            assertThat(Files.readAllLines(peer.resolve("requests.jsonl")).stream()
                    .filter(line -> line.contains("\"method\":\"initialize\""))).hasSize(1);

            expireSnapshot();
            var start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var first = executor.submit(() -> {
                    start.await();
                    return preflight(token, request);
                });
                var second = executor.submit(() -> {
                    start.await();
                    return preflight(token, request);
                });
                start.countDown();
                for (var pending : List.of(first, second)) {
                    var refreshed = pending.get(45, TimeUnit.SECONDS);
                    assertThat(refreshed.getStatus()).isEqualTo(200);
                    assertThat(objectMapper.readTree(refreshed.getContentAsString())
                            .at("/data/catalog/catalog_revision").asLong()).isEqualTo(2);
                }
            }
            assertThat(Files.readAllLines(peer.resolve("requests.jsonl")).stream()
                    .filter(line -> line.contains("\"method\":\"initialize\""))).hasSize(2);
            var run = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Verify shared catalog launch");
            assertThat(jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id = ?", String.class, run))
                    .isEqualTo(workerId);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT cast(model_resolution_json AS jsonb)->'catalog'->>'catalog_revision'
                    FROM runs WHERE id = ?
                    """, String.class, run)).isEqualTo("2");
            assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
        } finally {
            AcpShellFixture.cleanup(peer);
        }
    }

    @Test
    @EnabledIf("hasProcessSupervisor")
    void standaloneRefreshesExpiredSnapshotThroughTheLocalAdapter() throws Exception {
        Path peer = Files.createDirectory(tempDir.resolve("standalone-catalog-peer"));
        settingsService.updateRuntimeAgentLaunchCommand("qwen", AcpShellFixture.command(peer, "normal"), "test");
        try (var node = startDiscoveryWorker(ApplicationRole.STANDALONE)) {
            var catalog = node.context().getBean(CodingAgentModelCatalogPort.class);
            var first = catalog.loadSharedSnapshot("qwen").orElseThrow();
            assertThat(first.models()).extracting(AcpModelInfo::modelId).containsExactly("fixture-model");
            expireSnapshot();
            var refreshed = catalog.loadSharedSnapshot("qwen").orElseThrow();
            assertThat(refreshed.catalogRevision()).isEqualTo(first.catalogRevision() + 1);
            assertThat(catalog.loadSharedSnapshot("qwen")).contains(refreshed);
            assertThat(Files.readAllLines(peer.resolve("requests.jsonl")).stream()
                    .filter(line -> line.contains("\"method\":\"initialize\""))).hasSize(2);
        } finally {
            AcpShellFixture.cleanup(peer);
        }
    }

    @Test
    void supersededLeaseAndSettingsCannotOverwriteNewCatalogAcrossProfiles() {
        var scopeA = selection("default");
        var scopeB = selection("partner");
        assertThat(scopeA.catalogKey()).isEqualTo(scopeB.catalogKey());
        var firstLookup = store.readOrRequest(scopeA);
        assertThat(firstLookup.snapshot()).isEmpty();
        var checkId = firstLookup.checkId().orElseThrow();
        assertThat(store.readOrRequest(scopeB).checkId()).contains(checkId);
        var worker = readyWorker(scopeA);
        var heartbeat = Duration.ofMinutes(2);
        assertThat(store.claim(scopeA, worker, heartbeat)).isEmpty();
        assertThat(store.claim(scopeA, worker, heartbeat, UUID.randomUUID())).isEmpty();
        var original = store.claim(scopeA, worker, heartbeat, checkId).orElseThrow();
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET refresh_json = jsonb_set(cast(refresh_json AS jsonb),
                  '{lease_until}', to_jsonb('2000-01-01T00:00:00Z'::text))::text WHERE profile_key = ?
                """, scopeA.catalogKey());
        var replacement = store.claim(scopeA, worker, heartbeat, checkId).orElseThrow();
        assertThat(replacement.attemptId()).isNotEqualTo(original.attemptId());
        var current = List.of(new AcpModelInfo("current", "Current", null));
        assertThat(store.finish(replacement, Outcome.PUBLISH, current, heartbeat)).isTrue();
        assertThat(store.finish(original, Outcome.PUBLISH,
                List.of(new AcpModelInfo("late", "Late", null)), heartbeat)).isFalse();
        assertThat(store.readOrRequest(scopeA).snapshot().orElseThrow().models()).isEqualTo(current);

        assertThat(store.readOrRequest(scopeB).snapshot().orElseThrow().models()).isEqualTo(current);
        store.requestCheck(scopeB, RefreshReason.MANUAL, heartbeat).orElseThrow();
        var otherWorker = readyWorker(scopeB);
        var otherProfileClaim = store.claim(scopeB, otherWorker, heartbeat).orElseThrow();
        advanceSettingsRevision();
        assertThat(store.finish(otherProfileClaim, Outcome.PUBLISH, current, heartbeat)).isFalse();
        assertThat(store.readOrRequest(selection("partner")).snapshot().orElseThrow().models()).isEqualTo(current);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM agent_model_catalog", Long.class)).isOne();
    }

    @Test
    void savedConfigurationClearsSnapshotAndSupersedesRunningCheck() throws Exception {
        var current = selection("default");
        store.readOrRequest(current);
        var worker = readyWorker(current);
        publishCatalog(current, worker);
        var heartbeat = Duration.ofMinutes(2);
        var check = store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow();
        assertThat(store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow().checkId())
                .isEqualTo(check.checkId());
        var claim = store.claim(current, worker, heartbeat).orElseThrow();

        String token = loginFresh("admin", "admin");
        mockMvc.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"coding_agent":"qwen","agent_launch_command":"qwen --acp --new-option"}
                                """))
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForMap("""
                SELECT configuration_revision, snapshot_json, refresh_json
                FROM agent_model_catalog WHERE profile_key = 'agent:qwen'
                """)).containsEntry("configuration_revision", 1L)
                .containsEntry("snapshot_json", null).containsEntry("refresh_json", null);
        assertThat(store.finish(claim, Outcome.PUBLISH, List.of(new AcpModelInfo("late", "Late", null)), heartbeat))
                .isFalse();
        assertThat(store.checkStatus(selection("default"), check.checkId(), heartbeat).state())
                .isEqualTo(CheckState.SUPERSEDED);
    }

    @Test
    void runtimeSettingsAndModelCatalogRollBackTogetherAfterInvalidation() {
        var current = selection("default");
        store.readOrRequest(current);
        var worker = readyWorker(current);
        publishCatalog(current, worker);
        var heartbeat = Duration.ofMinutes(2);
        var check = store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow();
        var claim = store.claim(current, worker, heartbeat).orElseThrow();
        var beforeCatalog = catalogConfiguration(current);
        String beforeCommand = settingsService.getRuntimeAgentLaunchCommand("qwen");
        String updatedCommand = beforeCommand + " --rollback-probe";
        var commands = fixtureContext.getBean(CodingAgentModelCatalogCommands.class);

        // The narrow owner bean must delegate through the MANDATORY store proxy.
        assertThatThrownBy(() -> commands.clearConfiguration("qwen"))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(catalogConfiguration(current)).isEqualTo(beforeCatalog);

        var command = new UpdateRuntimeSettingsCommand(null, "qwen", null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                updatedCommand, null, null, null, "test");
        var failure = new IllegalStateException("injected failure after model catalog invalidation");
        var transaction = new TransactionTemplate(fixtureContext.getBean(PlatformTransactionManager.class));
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var updated = settingsService.updateRuntimeSettings(command);
            assertThat(updated.agentLaunchCommand()).isEqualTo(updatedCommand);
            assertThat(selection("default").settingsRevision()).isEqualTo(current.settingsRevision() + 1);
            assertThat(catalogConfiguration(current))
                    .containsEntry("configuration_revision", ((Long) beforeCatalog.get("configuration_revision")) + 1)
                    .containsEntry("catalog_revision", ((Long) beforeCatalog.get("catalog_revision")) + 1)
                    .containsEntry("snapshot_json", null)
                    .containsEntry("refresh_json", null);
            throw failure;
        })).isSameAs(failure);

        assertThat(settingsService.getRuntimeAgentLaunchCommand("qwen")).isEqualTo(beforeCommand);
        assertThat(selection("default").settingsRevision()).isEqualTo(current.settingsRevision());
        assertThat(catalogConfiguration(current)).isEqualTo(beforeCatalog);
        assertThat(store.checkStatus(current, check.checkId(), heartbeat).state()).isEqualTo(CheckState.RUNNING);
        assertThat(store.finish(claim, Outcome.PUBLISH,
                List.of(new AcpModelInfo("after-rollback", "After rollback", null)), heartbeat)).isTrue();
    }

    @Test
    void firstRunDefaultModelRequiresCurrentSuccessfulCheck() throws Exception {
        var current = selection("default");
        var worker = readyWorker(current);
        var heartbeat = Duration.ofMinutes(2);
        var check = store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow();
        String token = loginFresh("admin", "admin");
        String previousModel = settingsService.getRuntimeSettings().defaultCodingModel();
        String newModel = "first-run-" + UUID.randomUUID();

        saveDefaultModel(token, UUID.randomUUID(), newModel, 409);
        saveDefaultModel(token, check.checkId(), newModel, 409);
        var claim = store.claim(current, worker, heartbeat).orElseThrow();
        assertThat(store.finish(claim, Outcome.FAILED, List.of(), heartbeat, "NO_MODELS")).isTrue();
        saveDefaultModel(token, check.checkId(), newModel, 409);
        assertThat(settingsService.getRuntimeSettings().defaultCodingModel()).isEqualTo(previousModel);
        assertThat(selection("default").settingsRevision()).isEqualTo(current.settingsRevision());

        var successful = store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow();
        assertThat(successful.checkId()).isNotEqualTo(check.checkId());
        var successfulClaim = store.claim(current, worker, heartbeat).orElseThrow();
        assertThat(store.finish(successfulClaim, Outcome.PUBLISH,
                List.of(new AcpModelInfo(newModel, "First run", null)), heartbeat)).isTrue();
        saveDefaultModel(token, check.checkId(), newModel, 409);
        assertThat(selection("default").settingsRevision()).isEqualTo(current.settingsRevision());

        saveDefaultModel(token, successful.checkId(), newModel, 200);
        assertThat(settingsService.getRuntimeSettings().defaultCodingModel()).isEqualTo(newModel);
        assertThat(selection("default").settingsRevision()).isEqualTo(current.settingsRevision() + 1);
    }

    private Map<String, Object> catalogConfiguration(Selection selection) {
        return jdbcTemplate.queryForMap("""
                SELECT configuration_revision, catalog_revision, snapshot_json, refresh_json
                FROM agent_model_catalog WHERE profile_key = ?
                """, selection.catalogKey());
    }

    private void saveDefaultModel(String token, UUID checkId, String model, int expectedStatus) throws Exception {
        mockMvc.perform(put("/api/settings/first-run/model").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("check_id", checkId, "model_id", model))))
                .andExpect(status().is(expectedStatus));
    }

    @Test
    void readsASoonExpiringSnapshotAndRejectsLateInvalidation() {
        var current = selection("default");
        store.readOrRequest(current);
        var worker = readyWorker(current);
        publishCatalog(current, worker);
        var original = store.readOrRequest(current).snapshot().orElseThrow();
        var heartbeat = Duration.ofMinutes(2);
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET snapshot_json = jsonb_set(cast(snapshot_json AS jsonb),
                  '{valid_until}', to_jsonb(?::text))::text WHERE profile_key = ?
                """, java.time.Instant.now().plus(Duration.ofMinutes(4)).toString(), current.catalogKey());
        assertThat(store.readOrRequest(current).snapshot()).contains(original);
        assertThat(store.claim(current, worker, heartbeat)).isEmpty();
        var scheduled = store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow();
        assertThat(store.requestCheck(current, RefreshReason.MANUAL, heartbeat).orElseThrow().checkId())
                .isEqualTo(scheduled.checkId());
        assertThat(store.readOrRequest(current).snapshot()).contains(original);
        assertThat(store.invalidateMissingModel(current.catalogKey(), original.catalogRevision(), "unknown")).isFalse();
        assertThat(store.invalidateMissingModel(current.catalogKey(), original.catalogRevision(), "fixture-model")).isTrue();
        assertThat(store.readOrRequest(current).snapshot()).isEmpty();
        publishCatalog(current, worker);
        assertThat(store.checkStatus(current, scheduled.checkId(), heartbeat).state()).isEqualTo(CheckState.SUCCEEDED);
        assertThat(store.invalidateMissingModel(current.catalogKey(), original.catalogRevision(), "fixture-model")).isFalse();
        assertThat(store.readOrRequest(current).snapshot()).isPresent();
    }

    @Test
    void acceptsManualCheckAndPollsItsStatus() throws Exception {
        jdbcTemplate.update("DELETE FROM run_workers WHERE worker_id LIKE 'fixture-%' AND worker_id NOT IN "
                + "(SELECT worker_id FROM runs WHERE worker_id IS NOT NULL)");
        String token = loginFresh("admin", "admin");
        var response = mockMvc.perform(post("/api/settings/coding-agent/check")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String id = objectMapper.readTree(response.getContentAsString()).at("/data/check_id").asText();
        mockMvc.perform(get("/api/settings/coding-agent/check/{checkId}", id)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value(org.hamcrest.Matchers.startsWith("WAITING_FOR_")));
    }

    @Test
    void failedOrBusyProbeDoesNotMakeAnExpiredSnapshotUsable() {
        var profile = selection("default");
        var cold = store.readOrRequest(profile);
        assertThat(cold.snapshot()).isEmpty();
        var heartbeat = Duration.ofMinutes(2);
        var worker = readyWorker(profile);
        var successful = store.claim(profile, worker, heartbeat, cold.checkId().orElseThrow()).orElseThrow();
        assertThat(store.finish(successful, Outcome.PUBLISH,
                List.of(new AcpModelInfo("model", "Model", null)), heartbeat)).isTrue();
        jdbcTemplate.update("""
                UPDATE agent_model_catalog SET snapshot_json = jsonb_set(cast(snapshot_json AS jsonb),
                  '{valid_until}', to_jsonb('2000-01-01T00:00:00Z'::text))::text WHERE profile_key = ?
                """, profile.catalogKey());
        var expired = store.readOrRequest(profile);
        assertThat(expired.snapshot()).isEmpty();
        var checkId = expired.checkId().orElseThrow();
        var busy = store.claim(profile, worker, heartbeat, checkId).orElseThrow();
        assertThat(store.finish(busy, Outcome.BUSY, List.of(), heartbeat)).isTrue();
        var fails = store.claim(profile, worker, heartbeat, checkId).orElseThrow();
        assertThat(store.finish(fails, Outcome.FAILED, List.of(), heartbeat, "NO_MODELS")).isTrue();
        var afterFailure = store.readOrRequest(profile);
        assertThat(afterFailure.snapshot()).isEmpty();
        assertThat(afterFailure.checkId()).isEmpty();
        assertThat(store.checkStatus(profile, checkId, heartbeat).errorCode()).isEqualTo("NO_MODELS");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT cast(refresh_json AS jsonb)->>'state' FROM agent_model_catalog WHERE profile_key = ?
                """, String.class, profile.catalogKey())).isEqualTo("FAILED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT cast(snapshot_json AS jsonb)->'models'->0->>'model_id'
                FROM agent_model_catalog WHERE profile_key = ?
                """, String.class, profile.catalogKey())).isEqualTo("model");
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
            assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
            assertThat(replica.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
        }
    }

    @Test
    void preparedRunCannotCommitAfterTheConfirmedCatalogWasReplaced() {
        var project = createProject("https://example.com/catalog-fence.git");
        var flow = createModelFlow("catalog-fence-flow");
        var selection = selection("default");
        var worker = readyWorker(selection);
        assertThat(store.readOrRequest(selection).snapshot()).isEmpty();
        publishCatalog(selection, worker);
        var request = objectMapper.convertValue(Map.of(
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Check durable catalog confirmation",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "model_catalog_confirmation", Map.of("schema_version", 1,
                        "profile_key", selection.catalogKey(), "catalog_revision", 1)), RunCreateRequest.class);
        var command = creationMapper.toCreateRunCommand(request, project.getId(), RunLaunchSource.RUN_CONSOLE);
        var admin = userRepository.findByUsername("admin").orElseThrow();

        var prepared = runPreparation.prepareRun(command, admin);
        expireSnapshot();
        assertThat(store.readOrRequest(selection).snapshot()).isEmpty();
        publishCatalog(selection, worker);
        assertThatThrownBy(prepared::persist).isInstanceOfSatisfying(RunModelException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo("RUN_MODEL_CONFIRMATION_STALE"));
        assertThat(runRepository.findById(prepared.runId())).isEmpty();
        assertThat(fixtureContext.getBeansOfType(AcpProcessLauncher.class)).isEmpty();
    }

    private Instant catalogInstant(Selection selection, String field) {
        return Instant.parse(jdbcTemplate.queryForObject("""
                SELECT cast(snapshot_json AS jsonb)->> ? FROM agent_model_catalog WHERE profile_key = ?
                """, String.class, field, selection.catalogKey()));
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
        var checkId = store.readOrRequest(selection).checkId().orElseThrow();
        var claim = store.claim(selection, worker, heartbeat, checkId).orElseThrow();
        assertThat(store.finish(claim, Outcome.PUBLISH,
                List.of(new AcpModelInfo("fixture-model", "Fixture", null)), heartbeat)).isTrue();
    }

    private ConfigurableApplicationContext startApiReplica() {
        return StandaloneTestEnvironment.application(ApiApplication.class)
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                        "--hgsdlc.application.role=api",
                        "--hgsdlc.worker.execution-profile-key=local");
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
        return new Selection("qwen", "default".equals(scope) ? "local" : scope, revision);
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
                tempDir.toString(), selection.executionProfileKey(), 3))).isTrue();
        assertThat(registry.recordSettingsApplied(worker, selection.settingsRevision(), 3)).isTrue();
        assertThat(registry.markReady(worker, selection.settingsRevision())).isTrue();
        return worker;
    }

    static boolean hasProcessSupervisor() {
        return OS.MAC.isCurrentOs() || OS.LINUX.isCurrentOs() && Files.isExecutable(supervisorPath());
    }

    private static Path supervisorPath() {
        return Path.of(System.getProperty("hgsdlc.process-supervisor.path", "/usr/local/bin/hgsdlc-process-supervisor"));
    }

    private DiscoveryWorker startDiscoveryWorker(ApplicationRole role) throws Exception {
        return startDiscoveryWorker(role, null);
    }

    private DiscoveryWorker startDiscoveryWorker(ApplicationRole role, Path profile) throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("discovery-worker")).toRealPath();
        String roleName = role.name().toLowerCase(Locale.ROOT);
        String workerId = roleName + "-model-catalog-worker-" + UUID.randomUUID();
        UUID volume = UUID.randomUUID();
        Files.writeString(root.resolve(".hgsdlc-volume-id"), volume.toString());
        int port;
        try (var socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        var lease = WorkerWorkspaceLease.acquire(root, volume, workerId);
        try {
            lease.bindWorkspace(null, false);
            var tickets = new LaunchTicketStore(lease.launchDirectory(), volume, workerId, objectMapper);
            var platform = OS.MAC.isCurrentOs() ? new MacOsProcessGroups(tickets)
                    : LinuxSubreaperProcessLauncher.open(supervisorPath(), tempDir.resolve("control"), tickets, objectMapper);
            var processes = new WorkerRunProcesses(lease, volume, new Identity(workerId, UUID.randomUUID()),
                    new ManagedProcessController(tickets, platform));
            var resources = new WorkerProcessConfiguration.WorkerProcessResources(root, lease, processes);
            var application = role == ApplicationRole.WORKER ? WorkerApplication.class : HgdSdlcApplication.class;
            var context = StandaloneTestEnvironment.application(application)
                    .initializers(candidate -> {
                        if (profile != null) {
                            org.springframework.boot.test.util.TestPropertyValues.of("HGSDLC_AGENT_PROFILE_FILE=" + profile)
                                    .applyTo(candidate);
                        }
                    })
                    .initializers(candidate -> candidate.addBeanFactoryPostProcessor(beans -> {
                        var definition = (AbstractBeanDefinition) beans.getBeanDefinition("workerProcessResources");
                        definition.setInstanceSupplier(() -> resources);
                    }))
                    .run("--server.address=127.0.0.1", "--server.port=" + port,
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.liquibase.enabled=false", "--spring.jmx.enabled=false",
                        "--hgsdlc.application.role=" + roleName,
                        "--hgsdlc.worker.id=" + workerId, "--hgsdlc.worker.execution-profile-key=local",
                        "--hgsdlc.worker.endpoint=http://127.0.0.1:" + port,
                        "--hgsdlc.worker.workspace-root=" + root, "--hgsdlc.worker.workspace-volume-id=" + volume);
            return new DiscoveryWorker(context, lease);
        } catch (Exception | Error failure) {
            try {
                lease.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private record DiscoveryWorker(ConfigurableApplicationContext context, WorkerWorkspaceLease lease)
            implements AutoCloseable {
        @Override
        public void close() throws IOException {
            try {
                context.close();
            } finally {
                lease.close();
            }
        }
    }

    private Void awaitColdCatalog(CountDownLatch go, String token) throws Exception {
        go.await();
        mockMvc.perform(get("/api/settings/coding-agent/models").param("coding_agent", "qwen")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable());
        return null;
    }
}
