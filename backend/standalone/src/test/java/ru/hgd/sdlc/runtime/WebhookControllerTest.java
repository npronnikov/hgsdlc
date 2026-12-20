package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class WebhookControllerTest extends RuntimeIntegrationTestBase {
    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        jdbcTemplate.execute("DELETE FROM outbound_hook_record");
        jdbcTemplate.execute("DELETE FROM run_outbound_hook");
        jdbcTemplate.execute("DELETE FROM outbound_hook");

        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void managesWebhookSettingsAndCatalogs() throws Exception {
        mockMvc.perform(get("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outbound_enabled").value(false));

        mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "outbound_enabled", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outbound_enabled").value(true));

        mockMvc.perform(post("/api/projects/{projectId}/webhooks/outbound", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "deploy-done",
                                "display_name", "Deploy done",
                                "url", "https://ci.example.com/hook",
                                "method", "POST",
                                "event", "RUN_COMPLETED",
                                "header_name", "X-API-Key",
                                "token", "secret"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.name").value("deploy-done"))
                .andExpect(jsonPath("$.data.event").value("RUN_COMPLETED"))
                .andExpect(jsonPath("$.data.header_name").value("X-API-Key"))
                .andExpect(jsonPath("$.data.token_masked").value(true))
                .andExpect(jsonPath("$.data.paused_deliveries_count").value(0))
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andExpect(jsonPath("$.data.secret_ref").doesNotExist());

        mockMvc.perform(get("/api/webhooks/outbound").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/webhooks/settings").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());

    }

    @Test
    void projectCatalogsAndSwitchesAreIndependent() throws Exception {
        Project other = createProject(projectRepoUrl(project));
        String hookPath = "/api/projects/{projectId}/webhooks/outbound";
        String settingsPath = "/api/projects/{projectId}/webhooks/settings";
        String payload = objectMapper.writeValueAsString(Map.of(
                "name", "same-name", "display_name", "Same name",
                "url", "https://ci.example.com/hook", "method", "POST", "event", "GATE_WAITING"));

        var first = mockMvc.perform(post(hookPath, project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated()).andReturn();
        UUID firstId = UUID.fromString(objectMapper.readTree(readBody(first)).path("data").path("id").asText());
        mockMvc.perform(post(hookPath, other.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated());
        mockMvc.perform(post(hookPath, project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put(settingsPath, project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outbound_enabled\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get(settingsPath, other.getId()).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.outbound_enabled").value(false));
        mockMvc.perform(put(settingsPath, other.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(hookPath + "/{id}", other.getId(), firstId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(hookPath + "/{id}", other.getId(), firstId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(hookPath + "/{id}/resume", other.getId(), firstId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(hookPath + "/{id}/resume", project.getId(), firstId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.resumed_count").value(0));
        mockMvc.perform(get(hookPath, project.getId()).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void productOwnerCannotChangeWebhooksAndOtherTeamCannotReadThem() throws Exception {
        var team = createTeam("webhook-access");
        Project own = createProject(projectRepoUrl(project), team.getId());
        String username = "po-hook-" + UUID.randomUUID().toString().substring(0, 8);
        createTeamUser(username, "password123", TeamRole.PRODUCT_OWNER, team.getId());
        String ownerToken = login(username, "password123");

        mockMvc.perform(get("/api/projects/{projectId}/webhooks/settings", own.getId())
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", own.getId())
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outbound_enabled\":true}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/projects/{projectId}/webhooks/outbound/{id}/resume", own.getId(), UUID.randomUUID())
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void resumesPausedDeliveriesForOnlyTheSelectedHook() throws Exception {
        String hookPath = "/api/projects/{projectId}/webhooks/outbound";
        String payload = objectMapper.writeValueAsString(Map.of(
                "name", "resume-hook", "display_name", "Resume hook", "url", "https://example.test/hook",
                "event", "RUN_COMPLETED", "method", "POST"));
        var result = mockMvc.perform(post(hookPath, project.getId()).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated()).andReturn();
        UUID hook = UUID.fromString(objectMapper.readTree(readBody(result)).path("data").path("id").asText());
        UUID run = UUID.randomUUID();
        persistOwnedRunFixture(RunEntity.builder().id(run).projectId(project.getId()).targetBranch("main")
                .flowCanonicalName("test@1").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT").status(RunStatus.QUEUED)
                .currentNodeId("start").featureRequest("Paused delivery fixture").createdBy("test").createdAt(Instant.now()).build());
        UUID delivery = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at,
                    attempt_count,pause_reason,paused_at)
                VALUES (?,?,?,'RUN_COMPLETED','{}',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,3,'SECRET_UNAVAILABLE',CURRENT_TIMESTAMP)
                """, delivery, run, hook);
        mockMvc.perform(get(hookPath + "/{id}", project.getId(), hook).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.paused_deliveries_count").value(1));
        mockMvc.perform(post(hookPath + "/{id}/resume", project.getId(), hook).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.resumed_count").value(1));
        mockMvc.perform(post(hookPath + "/{id}/resume", project.getId(), hook).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.resumed_count").value(0));
        assertThatDeliveryResumed(delivery);
    }

    private void assertThatDeliveryResumed(UUID id) {
        org.assertj.core.api.Assertions.assertThat(jdbcTemplate.queryForMap("""
                SELECT pause_reason, paused_at, attempt_count, payload_json FROM notification_deliveries WHERE id=?
                """, id)).containsEntry("PAUSE_REASON", null).containsEntry("PAUSED_AT", null)
                .containsEntry("ATTEMPT_COUNT", 0).containsEntry("PAYLOAD_JSON", "{}");
    }

    @Test
    void hookNamesRejectUppercaseSpacesNumbersAndSpecialCharacters() throws Exception {
        for (String invalidName : java.util.List.of("Hook-name", "hook name", "hook-123", "hook.name")) {
            mockMvc.perform(post("/api/projects/{projectId}/webhooks/outbound", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", invalidName,
                                    "display_name", "Invalid hook",
                                    "url", "https://ci.example.com/hook",
                                    "method", "POST",
                                    "event", "RUN_COMPLETED"
                            ))))
                    .andExpect(status().isBadRequest());

        }
    }


    @ParameterizedTest
    @ValueSource(strings = {"omitted", "empty", "legacy"})
    void createRunDispatchesProjectHooksWithoutSelection(String selection) throws Exception {
        var flow = createPublishedFlow("webhook-out-flow", terminalOnlyFlowYaml("webhook-out-flow"), "complete");
        AtomicReference<String> receivedHeader = new AtomicReference<>();
        CountDownLatch requestReceived = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            receivedHeader.set(exchange.getRequestHeaders().getFirst("X-Webhook-Token"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            requestReceived.countDown();
        });
        server.start();

        try {
            mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("outbound_enabled", true))))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/projects/{projectId}/webhooks/outbound", project.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", "completion-audit",
                                    "display_name", "Completion audit",
                                    "url", "http://127.0.0.1:" + server.getAddress().getPort() + "/hook",
                                    "method", "POST",
                                    "event", "RUN_COMPLETED",
                                    "header_name", "X-Webhook-Token",
                                    "token", "custom-secret"
                            ))))
                    .andExpect(status().isCreated())
                    .andReturn();

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("project_id", project.getId());
            payload.put("target_branch", "main");
            payload.put("flow_canonical_name", flow.getCanonicalName());
            payload.put("feature_request", "Outbound hook test");
            payload.put("launch_source", "run_console");
            payload.put("ai_session_mode", "isolated_attempt_sessions");
            payload.put("publish_mode", "local");
            if (selection.equals("empty")) {
                payload.put("outbound_hooks", java.util.List.of());
            } else if (selection.equals("legacy")) {
                // Old clients may still send a selection; it must not limit delivery.
                payload.put("outbound_hooks", java.util.List.of(Map.of("hook_id", UUID.randomUUID().toString())));
            }

            var runResult = mockMvc.perform(post("/api/runs")
                            .header("Authorization", "Bearer " + token)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(payload)))
                    .andExpect(status().isCreated())
                    .andReturn();
            UUID runId = UUID.fromString(objectMapper.readTree(readBody(runResult)).path("data").path("run_id").asText());
            wakeOwnedRun(runId);
            waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
            org.junit.jupiter.api.Assertions.assertTrue(requestReceived.await(2, TimeUnit.SECONDS));
            org.junit.jupiter.api.Assertions.assertEquals("custom-secret", receivedHeader.get());
            // The HTTP receiver responds before the post-commit delivery is recorded in the database.
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject(
                            "SELECT count(*) FROM outbound_hook_record WHERE run_id=?", Integer.class, runId)));

            var otherTeam = createTeam("webhook-history");
            String otherUser = "hook-view-" + UUID.randomUUID().toString().substring(0, 8);
            createTeamUser(otherUser, "password123", TeamRole.PRODUCT_OWNER, otherTeam.getId());
            mockMvc.perform(get("/api/runs/{runId}/outbound-records", runId)
                            .header("Authorization", "Bearer " + login(otherUser, "password123")))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get("/api/runs/{runId}/outbound-records", runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].hook_name").value("completion-audit"))
                    .andExpect(jsonPath("$.data[0].event").value("RUN_COMPLETED"))
                    .andExpect(jsonPath("$.data[0].payload.event").value("RUN_COMPLETED"))
                    .andExpect(jsonPath("$.data[0].payload.runId").value(runId.toString()))
                    .andExpect(jsonPath("$.data[0].payload.projectId").doesNotExist())
                    .andExpect(jsonPath("$.data[0].payload.projectName").value(project.getName()))
                    .andExpect(jsonPath("$.data[0].payload.publishMode").value("LOCAL"))
                    .andExpect(jsonPath("$.data[0].payload.prCommitStrategy").doesNotExist())
                    .andExpect(jsonPath("$.data[0].http_status").value(204));
        } finally {
            server.stop(0);
        }
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Webhook test terminal flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
