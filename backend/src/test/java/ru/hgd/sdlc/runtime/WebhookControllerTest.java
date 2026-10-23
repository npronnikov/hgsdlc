package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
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
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class WebhookControllerTest extends RuntimeIntegrationTestBase {
    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        jdbcTemplate.execute("DELETE FROM outbound_hook_record");
        jdbcTemplate.execute("DELETE FROM run_inbound_hook");
        jdbcTemplate.execute("DELETE FROM run_outbound_hook");
        jdbcTemplate.execute("DELETE FROM inbound_hook");
        jdbcTemplate.execute("DELETE FROM outbound_hook");

        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void managesWebhookSettingsAndCatalogs() throws Exception {
        mockMvc.perform(get("/api/webhooks/settings")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inbound_enabled").value(false))
                .andExpect(jsonPath("$.data.outbound_enabled").value(false));

        mockMvc.perform(put("/api/webhooks/settings")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "inbound_enabled", true,
                                "outbound_enabled", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inbound_enabled").value(true))
                .andExpect(jsonPath("$.data.outbound_enabled").value(true));

        mockMvc.perform(post("/api/webhooks/outbound")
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
                .andExpect(jsonPath("$.data.token_masked").value(true));

        mockMvc.perform(post("/api/webhooks/inbound")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "jenkins",
                                "display_name", "Jenkins",
                                "require_api_key", false
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("jenkins"))
                .andExpect(jsonPath("$.data.inbound_url").value("/api/webhooks/in/jenkins"));
    }

    @Test
    void hookNamesRejectUppercaseSpacesNumbersAndSpecialCharacters() throws Exception {
        for (String invalidName : java.util.List.of("Hook-name", "hook name", "hook-123", "hook.name")) {
            mockMvc.perform(post("/api/webhooks/outbound")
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

            mockMvc.perform(post("/api/webhooks/inbound")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", invalidName,
                                    "display_name", "Invalid hook",
                                    "require_api_key", false
                            ))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void inboundReceiverUpsertsRunHookByNameAndListsItForRun() throws Exception {
        var flow = createPublishedFlow("webhook-in-flow", terminalOnlyFlowYaml("webhook-in-flow"), "complete");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Inbound hook test");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(put("/api/webhooks/settings")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("inbound_enabled", true))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/webhooks/inbound")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "jenkins",
                                "display_name", "Jenkins",
                                "require_api_key", false
                        ))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/webhooks/in/jenkins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "runId", runId.toString(),
                                "value", "deployed",
                                "payload", Map.of("buildNumber", 42)
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.updated").value(true))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.meta").doesNotExist())
                .andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(jsonPath("$.run_id").doesNotExist())
                .andExpect(jsonPath("$.hook_id").doesNotExist())
                .andExpect(jsonPath("$.value").doesNotExist());

        mockMvc.perform(get("/api/runs/{runId}/inbound-hooks", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].hook_name").value("jenkins"))
                .andExpect(jsonPath("$.data[0].value").value("deployed"))
                .andExpect(jsonPath("$.data[0].payload.buildNumber").value(42));
    }

    @Test
    void inboundReceiverReturnsFlatErrors() throws Exception {
        var flow = createPublishedFlow("webhook-in-errors-flow", terminalOnlyFlowYaml("webhook-in-errors-flow"), "complete");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Inbound hook error test");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(put("/api/webhooks/settings")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("inbound_enabled", true))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/webhooks/inbound")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "jenkins",
                                "display_name", "Jenkins",
                                "require_api_key", false
                        ))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/webhooks/in/no-such-hook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "runId", runId.toString(),
                                "value", "deployed"
                        ))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.code").value("not_found"))
                .andExpect(jsonPath("$.message").value("Inbound hook not found: no-such-hook"))
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.meta").doesNotExist());

        mockMvc.perform(post("/api/webhooks/in/jenkins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "runId", "00000000-0000-0000-0000-000000000000",
                                "value", "deployed"
                        ))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.code").value("not_found"))
                .andExpect(jsonPath("$.message").value("Run not found: 00000000-0000-0000-0000-000000000000"));

        mockMvc.perform(post("/api/webhooks/in/jenkins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("value", "deployed"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.code").value("validation_error"))
                .andExpect(jsonPath("$.message").value("runId is required"));

        mockMvc.perform(post("/api/webhooks/in/jenkins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"runId":"not-a-uuid","value":"deployed"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.code").value("validation_error"))
                .andExpect(jsonPath("$.message").value("Invalid request body"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"omitted", "empty", "legacy"})
    void createRunDispatchesGlobalHooksWithoutSelection(String selection) throws Exception {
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
            mockMvc.perform(put("/api/webhooks/settings")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("outbound_enabled", true))))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/webhooks/outbound")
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
            waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
            org.junit.jupiter.api.Assertions.assertTrue(requestReceived.await(2, TimeUnit.SECONDS));
            org.junit.jupiter.api.Assertions.assertEquals("custom-secret", receivedHeader.get());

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
