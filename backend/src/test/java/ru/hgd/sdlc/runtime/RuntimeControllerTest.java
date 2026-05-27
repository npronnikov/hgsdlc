package ru.hgd.sdlc.runtime;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeControllerTest extends RuntimeIntegrationTestBase {

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepo();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void unauthenticatedGetRunsReturns401() throws Exception {
        mockMvc.perform(get("/api/runs"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unauthenticatedGetRunByIdReturns401() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unauthenticatedPostGateApproveReturns401() throws Exception {
        mockMvc.perform(post("/api/gates/{gateId}/approve", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getNonExistentRunReturns404() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void createRunReturns201WithRunId() throws Exception {
        var flow = createPublishedFlow("ctrl-create-flow", terminalOnlyFlowYaml("ctrl-create-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run test",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.status").isString())
                .andExpect(jsonPath("$.data.flow_canonical_name").value(flow.getCanonicalName()));
    }

    @Test
    void createRunPersistsEnvPayload() throws Exception {
        var flow = createPublishedFlow("ctrl-env-flow", terminalOnlyFlowYaml("ctrl-env-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run env test",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1")
        ));

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertTrue(run.getEnvironmentJson() != null && run.getEnvironmentJson().contains("ticket"));
    }

    @Test
    void createRunFailsWhenRequiredEnvMissing() throws Exception {
        var flow = createPublishedFlow("ctrl-env-required-flow", aiEnvFlowYaml("ctrl-env-required-flow"), "ai-step");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run missing env test",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1")
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value(containsString("Missing env variables: team")));
    }

    @Test
    void createRunAcceptsGateModePayload() throws Exception {
        var flow = createPublishedFlow("ctrl-gate-mode-flow", terminalOnlyFlowYaml("ctrl-gate-mode-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Gate mode payload test",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "gate_mode", "require_po_gates_only"
        ));

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals(RunGateMode.REQUIRE_PO_GATES_ONLY, run.getGateMode());
    }

    @Test
    void createRunDefaultsGateModeToRequireAll() throws Exception {
        var flow = createPublishedFlow("ctrl-default-gate-mode-flow", terminalOnlyFlowYaml("ctrl-default-gate-mode-flow"), "complete");

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Default gate mode payload test",
                "isolated_attempt_sessions",
                null
        );
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals(RunGateMode.REQUIRE_ALL_GATES, run.getGateMode());
    }

    @Test
    void createRunWithoutIdempotencyKeyReturns400() throws Exception {
        var flow = createPublishedFlow("ctrl-idempotency-flow", terminalOnlyFlowYaml("ctrl-idempotency-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Missing key test",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cancelRunWaitingAtGateReturns200() throws Exception {
        var flow = createPublishedFlow("ctrl-cancel-flow", approvalFlowYaml("ctrl-cancel-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Cancel test");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()))
                .andExpect(jsonPath("$.data.status").isString());
    }

    @Test
    void getRunListReturnsPaginatedRuns() throws Exception {
        var flow = createPublishedFlow("ctrl-list-flow", terminalOnlyFlowYaml("ctrl-list-flow"), "complete");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "List test");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(get("/api/runs")
                        .param("limit", "10")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].run_id").isString())
                .andExpect(jsonPath("$.data[0].status").isString());
    }

    @Test
    void gateInboxListsOpenGatesForCurrentUser() throws Exception {
        var flow = createPublishedFlow("ctrl-inbox-flow", approvalFlowYaml("ctrl-inbox-flow"), "implement-change");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Inbox test");
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_DECISION);

        mockMvc.perform(get("/api/gates/inbox")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].gate_id").value(gate.getId().toString()));
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Controller test terminal flow
                status: published
                start_node_id: complete
                rule_refs: []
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

    private String approvalFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Approval Flow
                description: Controller test approval flow
                status: published
                start_node_id: implement-change
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "ctrl test" >> README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: review-change
                    on_failure:
                      transition: complete

                  - id: review-change
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String aiEnvFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Env Flow
                description: Controller test AI env flow
                status: published
                start_node_id: ai-step
                rule_refs: []
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-step
                    title: AI Step
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      Use ticket ${env.ticket} and team ${env["team"]}.
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
