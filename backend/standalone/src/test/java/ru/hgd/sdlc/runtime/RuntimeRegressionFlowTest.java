package ru.hgd.sdlc.runtime;

import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class RuntimeRegressionFlowTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    @Autowired
    private ExecutionArtifactVersionRepository artifactVersionRepository;

    @SpyBean
    private ScmPrService scmPrService;

    private String token;
    private Project project;
    private Path remoteRepo;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "require_po_gates_only, DEV, PRODUCT_OWNER, true",
            "require_po_gates_only, PRODUCT_OWNER, QA, false",
            "require_po_gates_only, TEAM_MEMBER, QA, true",
            "skip_all_gates, PRODUCT_OWNER, QA, true",
            "require_all_gates, DEV, QA, false",
            "require_all_gates, PRODUCT_OWNER, QA, false",
            "require_all_gates, TEAM_MEMBER, QA, false",
            "skip_all_gates, TEAM_MEMBER, QA, true"
    })
    void approvalModesUseEffectiveAssigneeWithoutReviewCycle(String mode, String assignee, String reviewer,
                                                            boolean skipped) throws Exception {
        String flowId = "mode-review";
        var flow = createPublishedFlow(flowId, """
                id: mode-review
                version: "1.0"
                canonical_name: mode-review@1.0
                title: Mode Review
                description: Mode integration
                status: published
                start_node_id: review
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    assignee: %s
                    reviewers: [%s]
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                """.formatted(assignee, reviewer), "review");
        UUID runId = launchWithGateMode(flow.getCanonicalName(), mode);
        assertHumanGateMode(runId, "review", GateKind.HUMAN_APPROVAL, assignee, skipped, "auto_on_approve");
        RunEntity run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals("role_review_v1", parseJson(run.getLaunchParamsJson()).path("human_approval_contract").asText());
        if (!skipped) {
            var gate = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId).getFirst();
            JsonNode payload = parseJson(gate.getPayloadJson());
            Assertions.assertEquals("role_review_v1", payload.path("human_approval_contract").asText());
            Assertions.assertEquals(reviewer, payload.path("reviewers").get(0).asText());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "require_all_gates, PRODUCT_OWNER, false",
            "require_all_gates, TEAM_MEMBER, false",
            "skip_all_gates, PRODUCT_OWNER, true",
            "skip_all_gates, TEAM_MEMBER, true",
            "require_po_gates_only, PRODUCT_OWNER, false",
            "require_po_gates_only, TEAM_MEMBER, true"
    })
    void inputModesUseAllowedRoleAndAutomaticSubmit(String mode, String role, boolean skipped) throws Exception {
        String flowId = "mode-input";
        var flow = createPublishedFlow(flowId, humanInputFlowYaml(flowId).replace("FLOW_CONFIGURATOR", role),
                "draft-questions");
        UUID runId = launchWithGateMode(flow.getCanonicalName(), mode);
        assertHumanGateMode(runId, "answer-questions", GateKind.HUMAN_INPUT, role, skipped, "auto_on_submit");
    }

    private UUID launchWithGateMode(String flowCanonicalName, String mode) throws Exception {
        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "project_id", project.getId(), "flow_canonical_name", flowCanonicalName,
                                "feature_request", "mode", "launch_source", "run_console",
                                "publish_mode", "local", "ai_session_mode", "isolated_attempt_sessions", "gate_mode", mode))))
                .andExpect(status().isCreated()).andReturn();
        UUID runId = UUID.fromString(parseJson(readBody(result)).path("data").path("run_id").asText());
        wakeOwnedRun(runId);
        return runId;
    }

    private void assertHumanGateMode(UUID runId, String nodeId, GateKind kind, String assignee,
                                     boolean skipped, String automaticRoute) throws Exception {
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), skipped ? RunStatus.COMPLETED : RunStatus.WAITING_GATE);
        var attempt = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId).stream()
                .filter(row -> nodeId.equals(row.getNodeId())).findFirst().orElseThrow();
        String kindName = kind.name().toLowerCase(java.util.Locale.ROOT);
        Assertions.assertEquals(kindName, attempt.getNodeKind());
        Assertions.assertEquals(skipped ? NodeExecutionStatus.SUCCEEDED : NodeExecutionStatus.WAITING_GATE, attempt.getStatus());
        var gates = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
        Assertions.assertEquals(skipped ? 0 : 1, gates.size());
        Assertions.assertEquals(skipped ? 1 : 0, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND node_execution_id=? AND event_type='gate_auto_skipped'
                """, Integer.class, runId, attempt.getId()));
        if (skipped) {
            var skipEvent = jdbcTemplate.queryForMap("""
                    SELECT gate_id, actor_type, actor_id, payload_json FROM audit_events
                    WHERE run_id=? AND node_execution_id=? AND event_type='gate_auto_skipped'
                    """, runId, attempt.getId());
            Assertions.assertNull(skipEvent.get("gate_id"));
            Assertions.assertEquals("SYSTEM", skipEvent.get("actor_type"));
            Assertions.assertEquals("runtime", skipEvent.get("actor_id"));
            Assertions.assertEquals(kindName, parseJson(skipEvent.get("payload_json").toString()).path("gate_kind").asText());
            String transition = jdbcTemplate.queryForObject("""
                    SELECT payload_json FROM audit_events WHERE run_id=? AND node_execution_id=? AND event_type='transition_applied'
                    """, String.class, runId, attempt.getId());
            Assertions.assertEquals(automaticRoute, parseJson(transition).path("transition").asText());
            Assertions.assertEquals("complete", parseJson(transition).path("target_node_id").asText());
        } else {
            var gate = gates.getFirst();
            Assertions.assertEquals(nodeId, run.getCurrentNodeId());
            Assertions.assertEquals(attempt.getId(), gate.getNodeExecutionId());
            Assertions.assertEquals(kind, gate.getGateKind());
            Assertions.assertEquals(kind == GateKind.HUMAN_INPUT ? GateStatus.AWAITING_INPUT : GateStatus.AWAITING_ASSIGNEE_DECISION,
                    gate.getStatus());
            Assertions.assertEquals(assignee, gate.getAssigneeRole());
            Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM audit_events WHERE run_id=? AND node_execution_id=? AND gate_id=?
                        AND event_type='gate_opened' AND actor_type='SYSTEM' AND actor_id='runtime'
                    """, Integer.class, runId, attempt.getId(), gate.getId()));
            Assertions.assertEquals(0, jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM audit_events WHERE run_id=? AND node_execution_id=? AND event_type='transition_applied'
                    """, Integer.class, runId, attempt.getId()));
        }
        Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM gate_review_cycles c JOIN gate_instances g ON g.id=c.gate_id WHERE g.run_id=?",
                Integer.class, runId));
        Assertions.assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM gate_review_slots s JOIN gate_review_cycles c ON c.id=s.review_cycle_id JOIN gate_instances g ON g.id=c.gate_id WHERE g.run_id=?",
                Integer.class, runId));
    }

    @Test
    void aiSuccessFlowCompletes() throws Exception {
        var flow = createPublishedFlow("ai-success-flow", aiFlowYaml("ai-success-flow", "Write short summary", false), "ai-start");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement success scenario");
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        MvcResult nodesResult = mockMvc.perform(get("/api/runs/{runId}/nodes", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = parseJson(readBody(nodesResult)).path("data");
        Assertions.assertEquals(2, nodes.size());
        Assertions.assertEquals("ai", nodes.get(0).path("node_kind").asText());
        Assertions.assertEquals("succeeded", nodes.get(0).path("status").asText());
    }

    @Test
    void aiFailureFlowEndsWithFailedRun() throws Exception {
        var flow = createPublishedFlow("ai-failure-flow", aiFlowYaml("ai-failure-flow", "[[FAIL]] trigger", true), "ai-start");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement failure scenario");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasFailureTransition = false;
        for (JsonNode event : events) {
            if ("transition_applied".equals(event.path("event_type").asText())
                    && "implicit_failure".equals(event.path("payload").path("transition").asText())) {
                hasFailureTransition = true;
                break;
            }
        }
        Assertions.assertTrue(hasFailureTransition, "Expected implicit_failure transition in audit");
    }

    @Test
    void aiFailureStillCapturesTokenUsageBeforeRunFails() throws Exception {
        var flow = createPublishedFlow(
                "ai-failure-token-usage-flow",
                aiFlowYaml("ai-failure-token-usage-flow", "[[FAIL]] [[TOKEN_USAGE_CODEX]] trigger", true),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Failed AI with usage");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertTrue(failed.getTokenUsageJson() != null && failed.getTokenUsageJson().contains("\"total_tokens\":165"));

        ru.hgd.sdlc.domain.execution.NodeExecutionEntity execution = nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)
                .stream()
                .filter((item) -> "ai-start".equals(item.getNodeId()))
                .findFirst()
                .orElseThrow();
        Assertions.assertTrue(execution.getTokenUsageJson() != null && execution.getTokenUsageJson().contains("\"total_tokens\":165"));

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        JsonNode capturedPayload = null;
        for (JsonNode event : events) {
            if ("token_usage_captured".equals(event.path("event_type").asText())) {
                capturedPayload = event.path("payload");
                break;
            }
        }
        Assertions.assertNotNull(capturedPayload, "Expected token_usage_captured event before failure handling");
        Assertions.assertEquals("ai-start", capturedPayload.path("node_id").asText());
        Assertions.assertEquals("codex", capturedPayload.path("coding_agent").asText());
        Assertions.assertEquals(120L, capturedPayload.path("usage").path("input_tokens").asLong());
        Assertions.assertEquals(45L, capturedPayload.path("usage").path("output_tokens").asLong());
        Assertions.assertEquals(165L, capturedPayload.path("usage").path("total_tokens").asLong());
        Assertions.assertTrue(capturedPayload.path("warnings").isArray());
    }

    @Test
    void aiAutoRetryOnConfiguredErrorsUsesAdditionalAttemptsThenOnFailure() throws Exception {
        var flow = createPublishedFlow(
                "ai-auto-retry-flow",
                aiAutoRetryFlowYaml("ai-auto-retry-flow", 2),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Auto retry on agent failure");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        long aiAttempts = executions.stream().filter((exec) -> "ai-start".equals(exec.getNodeId())).count();
        Assertions.assertEquals(3, aiAttempts, "attempts=2 should result in total 3 AI runs");

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        int scheduledRetries = 0;
        boolean hasFailureTransition = false;
        for (JsonNode event : events) {
            if ("node_auto_retry_scheduled".equals(event.path("event_type").asText())) {
                scheduledRetries++;
            }
            if ("transition_applied".equals(event.path("event_type").asText())
                    && "implicit_failure".equals(event.path("payload").path("transition").asText())) {
                hasFailureTransition = true;
            }
        }
        Assertions.assertEquals(2, scheduledRetries, "Expected exactly 2 scheduled auto-retries");
        Assertions.assertTrue(hasFailureTransition, "Expected implicit_failure transition after retries exhausted");
    }

    @Test
    void aiAutoRetrySkipsWhenErrorIsNotConfigured() throws Exception {
        var flow = createPublishedFlow(
                "ai-auto-retry-mismatch-flow",
                aiAutoRetryMismatchFlowYaml("ai-auto-retry-mismatch-flow"),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Retry mismatch");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        long aiAttempts = executions.stream().filter((exec) -> "ai-start".equals(exec.getNodeId())).count();
        Assertions.assertEquals(1, aiAttempts, "Expected no auto-retries for NODE_VALIDATION_FAILED mismatch");

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasAutoRetryAudit = false;
        for (JsonNode event : events) {
            if ("node_auto_retry_scheduled".equals(event.path("event_type").asText())) {
                hasAutoRetryAudit = true;
                break;
            }
        }
        Assertions.assertFalse(hasAutoRetryAudit, "Unexpected auto-retry for non-matching error");
    }

    @Test
    void commandSummaryWithoutRouteTriggersValidationFailureAndOnFailureTransition() throws Exception {
        var flow = createPublishedFlow(
                "command-summary-missing-route",
                commandSummaryMissingRouteFlowYaml("command-summary-missing-route"),
                "run-command"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Run command with summary");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        ru.hgd.sdlc.domain.execution.NodeExecutionEntity commandExecution = executions.stream()
                .filter((exec) -> "run-command".equals(exec.getNodeId()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Command execution not found"));
        Assertions.assertEquals("failed", commandExecution.getStatus().name().toLowerCase());
        Assertions.assertEquals("NODE_SUMMARY_VALIDATION_FAILED", commandExecution.getErrorCode());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasFailureTransition = false;
        for (JsonNode event : events) {
            if ("transition_applied".equals(event.path("event_type").asText())
                    && "implicit_failure".equals(event.path("payload").path("transition").asText())) {
                hasFailureTransition = true;
                break;
            }
        }
        Assertions.assertTrue(hasFailureTransition, "Expected implicit_failure transition for invalid command summary");
    }

    @Test
    void humanInputGateReadsMarkdownCopiedFromPreviousAiNode() throws Exception {
        String flowId = "ai-feature-intent-input";
        String yaml = humanInputFlowYaml(flowId)
                .replace("draft-questions", "ai-clarify-feature")
                .replace("answer-questions", "human-clarify-feature")
                .replace("questions.md", "feature-intent.md")
                .replace("type: command", "type: ai");
        var flow = createPublishedFlow(flowId, yaml, "ai-clarify-feature");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Clarify feature intent");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Assertions.assertEquals("human-clarify-feature", gate.getNodeId());

        String sourcePath = ".hgsdlc/nodes/ai-clarify-feature/attempt-1/feature-intent.md";
        String gatePath = ".hgsdlc/nodes/human-clarify-feature/attempt-1/feature-intent.md";
        Path runRoot = Path.of(run.getWorkspaceRoot());
        String sourceContent = Files.readString(runRoot.resolve(sourcePath));
        Assertions.assertFalse(sourceContent.isBlank(), "AI node must produce a non-empty Markdown artifact");
        Assertions.assertEquals(sourceContent, Files.readString(runRoot.resolve(gatePath)),
                "Opening the human gate must copy the AI artifact into the human node directory");
        var gateArtifact = artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKey(
                runId, "human-clarify-feature", "feature-intent").orElseThrow();
        Assertions.assertEquals(gate.getNodeExecutionId(), gateArtifact.getNodeExecutionId());
        Assertions.assertEquals(gate.getNodeExecutionId().toString(), gateArtifact.getIdentityKey());

        JsonNode payload = parseJson(gate.getPayloadJson());
        Assertions.assertEquals(gatePath, payload.path("human_input_artifacts").get(0).path("workspace_path").asText());
        Assertions.assertEquals(runRoot.resolve(sourcePath).toString(),
                payload.path("human_input_artifacts").get(0).path("source_path").asText());
        Assertions.assertEquals(1, payload.path("run_scope_changes").size());
        Assertions.assertEquals("nodes/ai-clarify-feature/attempt-1/feature-intent.md",
                payload.path("run_scope_changes").get(0).path("path").asText());

        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .param("path", gatePath))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.modified_content").value(sourceContent));
    }

    @Test
    void humanInputValidationFailurePreservesFilesAndAllowsResubmission() throws Exception {
        var flow = createPublishedFlow("human-input-validation-retry",
                humanInputFlowYaml("human-input-validation-retry"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Correct input after validation");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        JsonNode originalPayload = parseJson(gate.getPayloadJson());
        String path = ".hgsdlc/nodes/answer-questions/attempt-1/questions.md";
        String content = Files.readString(Path.of(run.getWorkspaceRoot()).resolve(path));

        // A valid request with unchanged artifact bytes is accepted, then rejected by owner-side validation.
        String invalidBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "First submission",
                "artifacts", List.of(Map.of(
                        "artifact_key", "questions",
                        "path", "questions.md",
                        "scope", "run",
                        "content_base64", encodeBase64(content)))));
        UUID invalidCommand = acceptGateCommand(runId, gate.getId(), "submit-input", invalidBody, "on_submit");
        awaitGateCommand(gate.getId(), invalidCommand, "invalid");
        waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);

        GateInstanceEntity failedGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.FAILED_VALIDATION, failedGate.getStatus());
        JsonNode failedPayload = parseJson(failedGate.getPayloadJson());
        Assertions.assertEquals(originalPayload.path("human_input_artifacts"), failedPayload.path("human_input_artifacts"));
        Assertions.assertEquals(originalPayload.path("run_scope_changes"), failedPayload.path("run_scope_changes"));
        Assertions.assertEquals(originalPayload.path("user_instructions"), failedPayload.path("user_instructions"));
        var rejected = failedPayload.path("worker_commands").get(0);
        Assertions.assertEquals(invalidCommand.toString(), rejected.path("command_id").asText());
        Assertions.assertEquals("INVALID", rejected.path("status").asText());
        Assertions.assertEquals("First submission", rejected.path("comment").asText());
        Assertions.assertFalse(rejected.path("errors").isEmpty());
        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .param("path", path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.modified_content").value(content));

        String corrected = content + "\nClarifications supplied.\n";
        String correctedBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", failedGate.getResourceVersion(),
                "comment", "Corrected submission",
                "artifacts", List.of(Map.of(
                        "artifact_key", "questions",
                        "path", "questions.md",
                        "scope", "run",
                        "content_base64", encodeBase64(corrected)))));
        UUID correctedCommand = acceptGateCommand(runId, gate.getId(), "submit-input", correctedBody, "on_submit");
        awaitGateCommand(gate.getId(), correctedCommand, "applied");
        Assertions.assertEquals(RunStatus.COMPLETED,
                waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED).getStatus());
        Assertions.assertEquals(corrected, Files.readString(Path.of(run.getWorkspaceRoot()).resolve(path)));
        var submittedArtifact = artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKey(
                runId, "answer-questions", "questions").orElseThrow();
        Assertions.assertEquals(gate.getNodeExecutionId(), submittedArtifact.getNodeExecutionId());
        Assertions.assertEquals(gate.getNodeExecutionId().toString(), submittedArtifact.getIdentityKey());
    }

    @Test
    void humanInputSubmitCompletesFlow() throws Exception {
        var flow = createPublishedFlow("human-input-flow", humanInputFlowYaml("human-input-flow"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect clarifications");
        RunEntity waiting = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        Assertions.assertEquals(RunStatus.WAITING_GATE, waiting.getStatus());

        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        String submitBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Answered",
                "artifacts", List.of(Map.of(
                        "artifact_key", "questions",
                        "path", "questions.md",
                        "scope", "run",
                        "content_base64", encodeBase64("# Questions\n\nQ1: answer\n")
                ))
        ));

        UUID command = acceptGateCommand(runId, gate.getId(), "submit-input", submitBody, "on_submit");
        awaitGateCommand(gate.getId(), command, "applied");

        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasGateSubmit = false;
        for (JsonNode event : events) {
            if ("gate_input_submitted".equals(event.path("event_type").asText())) {
                hasGateSubmit = true;
                break;
            }
        }
        Assertions.assertTrue(hasGateSubmit, "Expected gate_input_submitted event");
    }

    @Test
    void humanInputReworkThenSubmitCompletesFlow() throws Exception {
        var flow = createPublishedFlow(
                "human-input-rework-flow",
                humanInputReworkFlowYaml("human-input-rework-flow", "INPUT_REWORK_MARKER"),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect clarifications");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity firstGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        String reworkBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", firstGate.getResourceVersion(),
                "comment", "Need rework",
                "instruction", "Regenerate questions with clearer structure",
                "keep_changes", false,
                "session_policy", "new_session",
                "reviewed_artifact_version_ids", List.of()
        ));
        UUID rework = acceptGateCommand(runId, firstGate.getId(), "request-rework", reworkBody, "on_rework");
        awaitGateCommand(firstGate.getId(), rework, "applied");

        GateInstanceEntity secondGate = waitForDifferentGate(runId, firstGate.getId(), Duration.ofSeconds(10));
        Assertions.assertEquals(GateStatus.AWAITING_INPUT, secondGate.getStatus());

        String submitBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", secondGate.getResourceVersion(),
                "comment", "Answered after rework",
                "artifacts", List.of(Map.of(
                        "artifact_key", "questions",
                        "path", "questions.md",
                        "scope", "run",
                        "content_base64", encodeBase64("# Questions\n\nQ1: answer after rework\n")
                ))
        ));

        UUID submitted = acceptGateCommand(runId, secondGate.getId(), "submit-input", submitBody, "on_submit");
        awaitGateCommand(secondGate.getId(), submitted, "applied");

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasGateReworkRequested = false;
        boolean hasRevisitRequested = false;
        boolean hasWorkspaceRollbackApplied = false;
        boolean rollbackPayloadHasCheckpointDetails = false;
        boolean hasGateSubmit = false;
        for (JsonNode event : events) {
            String eventType = event.path("event_type").asText();
            if ("gate_rework_requested".equals(eventType)) {
                hasGateReworkRequested = true;
            }
            if ("revisit_requested".equals(eventType)) {
                hasRevisitRequested = true;
            }
            if ("workspace_rollback_applied".equals(eventType)) {
                hasWorkspaceRollbackApplied = true;
                JsonNode payload = event.path("payload");
                rollbackPayloadHasCheckpointDetails =
                        !payload.path("pre_attempt_sha").asText().isBlank()
                                && !payload.path("checkpoint_ref").asText().isBlank();
            }
            if ("gate_input_submitted".equals(eventType)) {
                hasGateSubmit = true;
            }
        }
        Assertions.assertTrue(hasGateReworkRequested, "Expected gate_rework_requested event");
        Assertions.assertTrue(hasRevisitRequested, "Expected revisit_requested event");
        Assertions.assertTrue(hasWorkspaceRollbackApplied, "Expected workspace_rollback_applied event");
        Assertions.assertTrue(rollbackPayloadHasCheckpointDetails, "Expected rollback audit payload to include checkpoint details");
        Assertions.assertTrue(hasGateSubmit, "Expected gate_input_submitted event");
    }

    @Test
    void humanApprovalReworkThenApproveCompletes() throws Exception {
        var flow = createPublishedFlow("rework-flow", humanApprovalFlowYaml("rework-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity firstGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String reworkBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", firstGate.getResourceVersion(),
                "comment", "Need refinements",
                "instruction", "Please improve naming",
                "keep_changes", true,
                "session_policy", "new_session",
                "reviewed_artifact_version_ids", List.of()
        ));
        UUID rework = acceptGateCommand(runId, firstGate.getId(), "request-rework", reworkBody, "on_rework");
        awaitGateCommand(firstGate.getId(), rework, "applied");

        GateInstanceEntity secondGate = waitForDifferentGate(runId, firstGate.getId(), Duration.ofSeconds(10));
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, secondGate.getStatus());

        String approveBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", secondGate.getResourceVersion(),
                "comment", "Approved",
                "reviewed_artifact_version_ids", List.of()
        ));
        UUID approval = acceptGateCommand(runId, secondGate.getId(), "approve", approveBody, "on_approve");
        awaitGateCommand(secondGate.getId(), approval, "applied");

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        List<GateInstanceEntity> gates = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
        Assertions.assertTrue(gates.size() >= 2);
        boolean hasRework = gates.stream().anyMatch(gate -> gate.getStatus() == GateStatus.REWORK_REQUESTED);
        boolean hasApproved = gates.stream().anyMatch(gate -> gate.getStatus() == GateStatus.APPROVED);
        Assertions.assertTrue(hasRework, "Expected rework gate in history");
        Assertions.assertTrue(hasApproved, "Expected approved gate in history");
    }

    @Test
    void failedReworkKeepsCurrentGateVisible() throws Exception {
        var flow = createPublishedFlow(
                "rework-failed-keeps-gate",
                humanApprovalFlowYaml("rework-failed-keeps-gate"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-change")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-change not found"));
        targetExecution.setPreAttemptSha(null);
        targetExecution.setCheckpointRef(null);
        targetExecution.setPreAttemptCreatedAt(null);
        nodeExecutionRepository.save(targetExecution);

        String reworkBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Need rework",
                "instruction", "Retry after rollback",
                "keep_changes", false,
                "session_policy", "new_session",
                "reviewed_artifact_version_ids", List.of()
        ));

        mockMvc.perform(post("/api/gates/{gateId}/request-rework", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reworkBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message", org.hamcrest.Matchers.containsString("PRE_ATTEMPT_SHA_NOT_FOUND")));

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("waiting_gate"))
                .andExpect(jsonPath("$.data.current_gate.gate_id").value(gate.getId().toString()))
                .andExpect(jsonPath("$.data.current_gate.status").value("awaiting_assignee_decision"));
    }

    @Test
    void aiCriticReworkLoopsBackToWriterAndCompletes() throws Exception {
        var flow = createPublishedFlow(
                "ai-critic-rework-flow",
                aiCriticReworkFlowYaml("ai-critic-rework-flow", false),
                "ai-write"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement with critic loop");
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        long writerAttempts = executions.stream().filter((exec) -> "ai-write".equals(exec.getNodeId())).count();
        long criticAttempts = executions.stream().filter((exec) -> "ai-critic".equals(exec.getNodeId())).count();
        Assertions.assertEquals(2, writerAttempts, "Writer should run twice after one rework");
        Assertions.assertEquals(2, criticAttempts, "Critic should run twice (rework then approve)");

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasAiReworkRequested = false;
        boolean hasOnReworkTransition = false;
        for (JsonNode event : events) {
            if ("ai_rework_requested".equals(event.path("event_type").asText())) {
                hasAiReworkRequested = true;
            }
            if ("transition_applied".equals(event.path("event_type").asText())
                    && "on_rework".equals(event.path("payload").path("transition").asText())) {
                hasOnReworkTransition = true;
            }
        }
        Assertions.assertTrue(hasAiReworkRequested, "Expected ai_rework_requested event");
        Assertions.assertTrue(hasOnReworkTransition, "Expected on_rework transition");
    }

    @Test
    void aiCriticReworkLoopExhaustionUsesOnFailureTransition() throws Exception {
        var flow = createPublishedFlow(
                "ai-critic-rework-exhausted-flow",
                aiCriticReworkFlowYaml("ai-critic-rework-exhausted-flow", true),
                "ai-write"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Loop until exhausted");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasLoopExhausted = false;
        boolean hasOnFailureTransition = false;
        for (JsonNode event : events) {
            if ("ai_rework_loop_exhausted".equals(event.path("event_type").asText())) {
                hasLoopExhausted = true;
            }
            if ("transition_applied".equals(event.path("event_type").asText())
                    && "implicit_failure".equals(event.path("payload").path("transition").asText())) {
                hasOnFailureTransition = true;
            }
        }
        Assertions.assertTrue(hasLoopExhausted, "Expected ai_rework_loop_exhausted event");
        Assertions.assertTrue(hasOnFailureTransition, "Expected implicit_failure transition after loop exhaustion");
    }

    @Test
    void terminalFlowCompletesImmediately() throws Exception {
        var flow = createPublishedFlow("terminal-flow", terminalOnlyFlowYaml("terminal-flow"), "complete");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "No-op flow");
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());

        MvcResult nodesResult = mockMvc.perform(get("/api/runs/{runId}/nodes", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode nodes = parseJson(readBody(nodesResult)).path("data");
        Assertions.assertEquals(1, nodes.size());
        Assertions.assertEquals("terminal", nodes.get(0).path("node_kind").asText());
        Assertions.assertEquals("succeeded", nodes.get(0).path("status").asText());
    }

    @Test
    void prRunWithoutChangesCompletesWithoutPublication() throws Exception {
        var flow = createPublishedFlow("terminal-pr-fail-flow", terminalOnlyFlowYaml("terminal-pr-fail-flow"), "complete");

        UUID runId = createPrRunViaApi(token, project.getId(), flow.getCanonicalName(), "Publish via PR");
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());
        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, completed.getPublishStatus());
        Assertions.assertEquals(
                RunPublishStatus.SKIPPED.name(),
                runRepositoryValue(runId, "main", "push_status")
        );
        Assertions.assertEquals(
                RunPublishStatus.SKIPPED.name(),
                runRepositoryValue(runId, "main", "pr_status")
        );
        Assertions.assertNull(completed.getPublishErrorStep());
        Assertions.assertNull(completed.getErrorCode());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode auditEvents = parseJson(readBody(auditResult)).path("data");
        boolean hasWaitingPublishAudit = false;
        for (JsonNode event : auditEvents) {
            if ("run_waiting_publish".equals(event.path("event_type").asText())) {
                hasWaitingPublishAudit = true;
                break;
            }
        }
        Assertions.assertTrue(hasWaitingPublishAudit, "Expected run_waiting_publish event");
    }

    @Test
    void prRunFailsAtCreatePrWithDiagnostics() throws Exception {
        var flow = createPublishedFlow("terminal-pr-create-fail-flow",
                publicationFlowWithReviewedChange("terminal-pr-create-fail-flow", "create-pr-change.txt"), "prepare");

        UUID runId = createPrRunViaApi(token, project.getId(), flow.getCanonicalName(), "Publish via PR");
        RunEntity waiting = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);

        Assertions.assertEquals("publish this change\n",
                Files.readString(Path.of(waiting.getWorkspaceRoot()).resolve("main/create-pr-change.txt")));

        stubRejectedPullRequest();

        approveOwnedPublicationGate(runId);

        RunEntity prFailed = waitForPublishErrorStep(runId, "create_pr", Duration.ofSeconds(15));
        Assertions.assertEquals(RunStatus.PUBLISH_FAILED, prFailed.getStatus());
        Assertions.assertEquals(RunPublishStatus.FAILED, prFailed.getPublishStatus());
        Assertions.assertEquals("PR_CREATION_FAILED", prFailed.getErrorCode());
        Assertions.assertTrue(prFailed.getErrorMessage().contains("pull request rejected by scm"),
                prFailed.getErrorMessage());
        Assertions.assertEquals(
                RunPublishStatus.SUCCEEDED.name(),
                runRepositoryValue(runId, "main", "push_status")
        );
        Assertions.assertEquals(
                RunPublishStatus.FAILED.name(),
                runRepositoryValue(runId, "main", "pr_status")
        );
        Assertions.assertNotNull(runRepositoryValue(runId, "main", "publish_commit_sha"));
        Assertions.assertNull(runRepositoryValue(runId, "main", "pr_url"));
    }

    @Test
    void retryAfterPushFailurePublishesTheReservedCommitInsteadOfNewHead() throws Exception {
        var flow = createPublishedFlow("terminal-pr-push-retry-flow",
                publicationFlowWithReviewedChange("terminal-pr-push-retry-flow", "push-retry-change.txt"), "prepare");

        UUID runId = createPrRunViaApi(token, project.getId(), flow.getCanonicalName(), "Publish push retry");
        RunEntity waiting = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        Path repositoryRoot = Path.of(waiting.getWorkspaceRoot()).resolve("main");
        String workBranch = waiting.getWorkBranch();
        String remoteRef = "refs/heads/" + workBranch;
        Path rejectPush = remoteRepo.resolve("hooks/pre-receive");
        Assertions.assertEquals("publish this change\n",
                Files.readString(repositoryRoot.resolve("push-retry-change.txt")));
        RunEntity pushFailed;
        try {
            Files.writeString(rejectPush, "#!/bin/sh\nexit 1\n");
            Assertions.assertTrue(rejectPush.toFile().setExecutable(true));
            approveOwnedPublicationGate(runId);
            pushFailed = waitForPublishErrorStep(runId, "push", Duration.ofSeconds(15));
        } finally {
            Files.deleteIfExists(rejectPush);
        }
        Assertions.assertEquals("PUBLISH_PUSH_UNCONFIRMED", pushFailed.getErrorCode());
        String committedSha = runRepositoryValue(runId, "main", "publish_commit_sha");
        Assertions.assertEquals(gitOutput(repositoryRoot, "git", "rev-parse", "HEAD").trim(), committedSha);
        Assertions.assertEquals("FAILED", runRepositoryValue(runId, "main", "push_status"));
        Assertions.assertNull(runRepositoryValue(runId, "main", "push_expected_remote_sha"));
        Assertions.assertTrue(gitOutput(remoteRepo, "git", "for-each-ref", "--format=%(objectname)", remoteRef).isBlank());

        Files.writeString(repositoryRoot.resolve("manual-change.txt"), "manual commit\n");
        gitOutput(repositoryRoot, "git", "add", ".");
        gitOutput(repositoryRoot, "git", "commit", "-m", "manual commit after push failure");
        String headAfterManualCommit = gitOutput(repositoryRoot, "git", "rev-parse", "HEAD").trim();
        Assertions.assertNotEquals(committedSha, headAfterManualCommit);

        stubCreatedPullRequest();
        mockMvc.perform(post("/api/runs/{runId}/publish/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        wakeOwnedRun(runId);

        RunEntity published = waitForRunStatus(runId, Duration.ofSeconds(15),
                RunStatus.AWAITING_MERGE, RunStatus.PUBLISH_FAILED);
        Assertions.assertEquals(RunStatus.AWAITING_MERGE, published.getStatus(),
                published.getErrorCode() + ": " + published.getErrorMessage());
        Assertions.assertEquals(committedSha, runRepositoryValue(runId, "main", "publish_commit_sha"));
        Assertions.assertEquals(committedSha, gitOutput(remoteRepo, "git", "rev-parse", remoteRef).trim());
        Assertions.assertEquals(headAfterManualCommit, gitOutput(repositoryRoot, "git", "rev-parse", "HEAD").trim());
        Assertions.assertEquals("SUCCEEDED", runRepositoryValue(runId, "main", "push_status"));
        Assertions.assertNull(runRepositoryValue(runId, "main", "push_expected_remote_sha"));
        Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id=? AND event_type='publish_push_reserved'
                """, Integer.class, runId));
    }

    @Test
    void retryPublishMovesRunToAwaitingMergeAfterTransientFailure() throws Exception {
        var flow = createPublishedFlow("terminal-pr-retry-flow",
                publicationFlowWithReviewedChange("terminal-pr-retry-flow", "retry-publish-change.txt"), "prepare");

        UUID runId = createPrRunViaApi(token, project.getId(), flow.getCanonicalName(), "Publish retry");
        RunEntity waiting = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.WAITING_GATE);

        Assertions.assertEquals("publish this change\n",
                Files.readString(Path.of(waiting.getWorkspaceRoot()).resolve("main/retry-publish-change.txt")));

        stubRejectedPullRequest();
        approveOwnedPublicationGate(runId);
        waitForPublishErrorStep(runId, "create_pr", Duration.ofSeconds(15));
        stubCreatedPullRequest();

        mockMvc.perform(post("/api/runs/{runId}/publish/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        wakeOwnedRun(runId);

        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.AWAITING_MERGE, RunStatus.PUBLISH_FAILED);
        Assertions.assertEquals(RunStatus.AWAITING_MERGE, completed.getStatus(),
                completed.getErrorCode() + ": " + completed.getErrorMessage());
        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, completed.getPublishStatus());
        Assertions.assertTrue(completed.getStatus().isActive());
        Assertions.assertEquals(
                RunPublishStatus.SUCCEEDED.name(),
                runRepositoryValue(runId, "main", "pr_status")
        );
        Assertions.assertNotNull(runRepositoryValue(runId, "main", "pr_url"));
        Assertions.assertEquals(1, runRepositoryValue(runId, "main", "pr_number", Integer.class));
    }

    @Test
    void aiValidationFailureRetryCreatesNewAttempt() throws Exception {
        var flow = createPublishedFlow(
                "ai-validation-retry-flow",
                aiValidationFailureFlowYaml("ai-validation-retry-flow"),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Retry validation failure");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());

        // Verify exactly one AI execution with attempt_no=1 failed
        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> nodesBefore =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> aiBefore = nodesBefore.stream()
                .filter((exec) -> "ai-start".equals(exec.getNodeId()))
                .toList();
        Assertions.assertEquals(1, aiBefore.size());
        Assertions.assertEquals(1, aiBefore.getFirst().getAttemptNo());
        Assertions.assertEquals("ai", aiBefore.getFirst().getNodeKind());
        Assertions.assertEquals("failed", aiBefore.getFirst().getStatus().name().toLowerCase());

        // Retry
        mockMvc.perform(post("/api/runs/{runId}/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()));
        wakeOwnedRun(runId);

        // Wait for a new attempt to reach FAILED, rather than observing the previous failure.
        awaitFailedAttempt(runId, 2);
        RunEntity failedAgain = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failedAgain.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failedAgain.getErrorCode());

        // Verify second attempt has attempt_no=2
        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> nodesAfter =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> aiAfter = nodesAfter.stream()
                .filter((exec) -> "ai-start".equals(exec.getNodeId()))
                .toList();
        Assertions.assertEquals(2, aiAfter.size());
        Assertions.assertEquals(1, aiAfter.get(0).getAttemptNo());
        Assertions.assertEquals(2, aiAfter.get(1).getAttemptNo());
        Assertions.assertEquals("ai", aiAfter.get(1).getNodeKind());

        // Verify audit event run_retry_requested present
        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasRetryAudit = false;
        for (JsonNode event : events) {
            if ("run_retry_requested".equals(event.path("event_type").asText())) {
                hasRetryAudit = true;
                break;
            }
        }
        Assertions.assertTrue(hasRetryAudit, "Expected run_retry_requested audit event");
    }

    @Test
    void aiValidationAutoRetryTakesPrecedenceOverAllowRetry() throws Exception {
        var flow = createPublishedFlow(
                "ai-validation-auto-retry-flow",
                aiValidationAutoRetryFlowYaml("ai-validation-auto-retry-flow", 2),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Validation auto-retry");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> nodesAfter =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        long aiAttempts = nodesAfter.stream().filter((exec) -> "ai-start".equals(exec.getNodeId())).count();
        Assertions.assertEquals(3, aiAttempts, "attempts=2 should produce total 3 attempts before final failure");
    }

    @Test
    void manualRetryAfterAutoRetryExhaustionRestartsSameAiNodeFromCheckpoint() throws Exception {
        var flow = createPublishedFlow(
                "ai-manual-retry-after-auto-retry-flow",
                aiAutoRetryFlowYaml("ai-manual-retry-after-auto-retry-flow", 2),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Manual retry after auto-retry exhaustion");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("AGENT_EXECUTION_FAILED", failed.getErrorCode());

        mockMvc.perform(post("/api/runs/{runId}/retry", runId)
                        .header("Authorization", "Bearer " + token))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.run_id").value(runId.toString()));
        wakeOwnedRun(runId);

        awaitFailedAttempt(runId, 4);
        RunEntity failedAgain = waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.FAILED);
        Assertions.assertEquals(RunStatus.FAILED, failedAgain.getStatus());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "ai-start");
        Assertions.assertTrue(executions.getFirst().getAttemptNo() >= 4);

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode events = parseJson(readBody(auditResult)).path("data");
        boolean hasWorkspaceRollbackApplied = false;
        boolean hasRollbackRetryAudit = false;
        for (JsonNode event : events) {
            if ("workspace_rollback_applied".equals(event.path("event_type").asText())) {
                hasWorkspaceRollbackApplied = true;
            }
            if ("run_retry_requested".equals(event.path("event_type").asText())
                    && event.path("payload").path("rollback_to_pre_attempt").asBoolean()) {
                hasRollbackRetryAudit = true;
            }
        }
        Assertions.assertTrue(hasWorkspaceRollbackApplied, "Expected workspace_rollback_applied event");
        Assertions.assertTrue(hasRollbackRetryAudit, "Expected rollback_to_pre_attempt marker on run_retry_requested");
    }

    @Test
    void aiMissingExpectedMutationDoesNotFailWhenFlowPolicyDisabled() throws Exception {
        var flow = createPublishedFlow(
                "ai-missing-mutation-policy-disabled-flow",
                aiMissingMutationPolicyDisabledFlowYaml("ai-missing-mutation-policy-disabled-flow"),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Missing mutation should not fail");
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());
        Assertions.assertEquals("terminal", completed.getCurrentNodeId());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        ru.hgd.sdlc.domain.execution.NodeExecutionEntity aiExecution = executions.stream()
                .filter((exec) -> "ai-start".equals(exec.getNodeId()))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals("succeeded", aiExecution.getStatus().name().toLowerCase());
        Assertions.assertNull(aiExecution.getErrorCode());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode auditEvents = parseJson(readBody(auditResult)).path("data");
        boolean hasIgnoredValidation = false;
        boolean hasFailedValidation = false;
        for (JsonNode event : auditEvents) {
            String eventType = event.path("event_type").asText();
            if ("node_validation_ignored".equals(eventType)) {
                hasIgnoredValidation = true;
            }
            if ("node_validation_failed".equals(eventType)) {
                hasFailedValidation = true;
            }
        }
        Assertions.assertTrue(hasIgnoredValidation, "Expected node_validation_ignored audit event");
        Assertions.assertFalse(hasFailedValidation, "Did not expect node_validation_failed audit event");
    }

    @Test
    void commandMissingProducedArtifactGlobDoesNotFailWhenFlowPolicyDisabled() throws Exception {
        var flow = createPublishedFlow(
                "command-missing-produced-artifact-glob-policy-disabled-flow",
                commandMissingProducedArtifactGlobPolicyDisabledFlowYaml("command-missing-produced-artifact-glob-policy-disabled-flow"),
                "command-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Missing produced artifact should not fail");
        RunEntity completed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        Assertions.assertEquals(RunStatus.COMPLETED, completed.getStatus());
        Assertions.assertEquals("terminal", completed.getCurrentNodeId());

        List<ru.hgd.sdlc.domain.execution.NodeExecutionEntity> executions =
                nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId);
        ru.hgd.sdlc.domain.execution.NodeExecutionEntity commandExecution = executions.stream()
                .filter((exec) -> "command-start".equals(exec.getNodeId()))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals("succeeded", commandExecution.getStatus().name().toLowerCase());
        Assertions.assertNull(commandExecution.getErrorCode());

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode auditEvents = parseJson(readBody(auditResult)).path("data");
        boolean hasIgnoredValidation = false;
        boolean hasFailedValidation = false;
        for (JsonNode event : auditEvents) {
            String eventType = event.path("event_type").asText();
            if ("node_validation_ignored".equals(eventType)) {
                hasIgnoredValidation = true;
            }
            if ("node_validation_failed".equals(eventType)) {
                hasFailedValidation = true;
            }
        }
        Assertions.assertTrue(hasIgnoredValidation, "Expected node_validation_ignored audit event");
        Assertions.assertFalse(hasFailedValidation, "Did not expect node_validation_failed audit event");
    }

    @Test
    void commandMissingProducedArtifactGlobFailsWhenFlowPolicyEnabled() throws Exception {
        var flow = createPublishedFlow(
                "command-missing-produced-artifact-glob-policy-enabled-flow",
                commandMissingProducedArtifactGlobPolicyEnabledFlowYaml("command-missing-produced-artifact-glob-policy-enabled-flow"),
                "command-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Missing produced artifact glob should fail");
        RunEntity failed = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);

        Assertions.assertEquals(RunStatus.FAILED, failed.getStatus());
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failed.getErrorCode());
        Assertions.assertEquals("terminal-fail", failed.getCurrentNodeId());
    }

    @Override
    protected UUID createRunViaApi(String authToken, UUID projectId, String flowName, String request) throws Exception {
        UUID runId = super.createRunViaApi(authToken, projectId, flowName, request);
        wakeOwnedRun(runId);
        return runId;
    }

    private void approveOwnedPublicationGate(UUID runId) throws Exception {
        var gate = waitForGateStatus(runId, Duration.ofSeconds(15), GateStatus.AWAITING_ASSIGNEE_DECISION);
        String body = objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.getResourceVersion(),
                "comment", "Approved", "reviewed_artifact_version_ids", List.of()));
        UUID command = acceptGateCommand(runId, gate.getId(), "approve", body, "on_approve");
        awaitGateCommand(gate.getId(), command, "applied");
    }

    private UUID acceptGateCommand(UUID runId, UUID gateId, String action, String body, String transition) throws Exception {
        var response = mockMvc.perform(post("/api/gates/{gateId}/" + action, gateId)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.gate_id").value(gateId.toString()))
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()))
                .andExpect(jsonPath("$.data.next_run_status").value("queued"))
                .andExpect(jsonPath("$.data.transition").value(transition))
                .andReturn();
        UUID command = UUID.fromString(parseJson(readBody(response)).path("data").path("command_id").asText());
        wakeOwnedRun(runId);
        return command;
    }

    private void awaitGateCommand(UUID gateId, UUID commandId, String outcome) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> mockMvc.perform(
                        get("/api/gates/{gateId}/commands/{commandId}", gateId, commandId)
                                .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.command_id").value(commandId.toString()))
                .andExpect(jsonPath("$.data.status").value(outcome))
                .andExpect(jsonPath("$.data.finished_at").exists()));
    }

    private void awaitFailedAttempt(UUID runId, int minimumAttempt) {
        await().atMost(Duration.ofSeconds(15)).until(() -> runRepository.findById(runId).orElseThrow().getStatus() == RunStatus.FAILED
                && nodeExecutionRepository.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "ai-start")
                        .getFirst().getAttemptNo() >= minimumAttempt);
    }

    private GateInstanceEntity waitForDifferentGate(UUID runId, UUID previousGateId, Duration timeout) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            List<GateInstanceEntity> gates = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId);
            if (!gates.isEmpty() && !gates.get(0).getId().equals(previousGateId)) {
                return gates.get(0);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for next gate", ex);
            }
        }
        Assertions.fail("Next gate was not opened in time");
        return null;
    }

    private String aiFlowYaml(String flowId, String instruction, boolean failureTerminal) {
        String successTerminal = failureTerminal ? "terminal-success" : "terminal";
        String failureNode = failureTerminal ? "terminal-failure" : "terminal";
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Flow
                description: Runtime AI test flow
                status: published
                start_node_id: ai-start
                failure_node_id: %s
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      %s
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: %s
                    on_failure:
                      transition: %s

                  - id: %s
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                %s
                """.formatted(
                flowId,
                flowId,
                failureNode,
                instruction,
                successTerminal,
                failureNode,
                successTerminal,
                failureTerminal
                        ? "\n  - id: terminal-failure\n    title: Failure Terminal\n    type: terminal\n    execution_context: []\n    produced_artifacts: []\n    expected_mutations: []\n"
                        : ""
        );
    }

    private String humanInputFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Flow
                description: Runtime human input flow
                status: published
                start_node_id: draft-questions
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "prepare questions"
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-questions
                        path: questions.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-questions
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

    private String commandSummaryMissingRouteFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Command Summary Missing Route
                description: Command emits step-summary without route
                status: published
                start_node_id: run-command
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: run-command
                    title: Run Command
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      cat <<'EOF'
                      STEP_SUMMARY:
                      ```json
                      {
                        "step_id": "run-command",
                        "attempt": 1,
                        "status": "done",
                        "actions": ["command_executed"]
                      }
                      ```
                      EOF
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: terminal-success
                    on_failure:
                      transition: terminal-fail

                  - id: terminal-success
                    title: Terminal Success
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanApprovalFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Approval Flow
                description: Runtime human approval flow
                status: published
                start_node_id: implement-change
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "change line" >> README.md
                    produced_artifacts:
                      - scope: run
                        path: summary.md
                        required: true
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
                      Review the changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanInputReworkFlowYaml(String flowId, String marker) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Rework Flow
                description: Runtime human input rework flow
                status: published
                start_node_id: draft-questions
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> README.md
                      echo "prepare questions" > questions.md
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-questions
                        path: questions.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-questions
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, marker);
    }

    private String publicationFlowWithReviewedChange(String flowId, String fileName) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Publication gate with prepared change
                status: published
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare changes
                    type: command
                    instruction: |
                      printf 'publish this change\\n' > %s
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: %s
                        required: true
                    on_success:
                      transition: review
                  - id: review
                    title: Review
                    type: human_approval
                    instruction: Review changes.
                    execution_context: []
                    assignee: TEAM_MEMBER
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: prepare
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                """.formatted(flowId, flowId, fileName, fileName);
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Runtime terminal-only flow
                status: published
                start_node_id: complete
                failure_node_id: complete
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

    private String aiValidationFailureFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Validation Failure Flow
                description: AI node fails because required expected_mutation is not produced by stub
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      Write summary (no mutation will be produced by stub)
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: terminal
                    on_failure:
                      transition: terminal-fail

                  - id: terminal
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Failure
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String aiCriticReworkFlowYaml(String flowId, boolean alwaysRework) {
        String criticInstructionMarker = alwaysRework ? "[[CRITIC_ALWAYS_REWORK]]" : "[[CRITIC_REWORK_ONCE]]";
        int maxLoopCount = alwaysRework ? 2 : 3;
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Critic Rework Flow
                description: Runtime AI critic loop flow
                status: published
                start_node_id: ai-write
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-write
                    title: AI Writer
                    type: ai
                    routing_type: static
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      Write implementation draft.
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: ai-critic
                    on_failure:
                      transition: terminal-fail

                  - id: ai-critic
                    title: AI Critic
                    type: ai
                    routing_type: dynamic
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      %s
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_done:
                      transition: terminal-done
                    on_failure:
                      transition: terminal-fail
                    on_rework:
                      transition: ai-write
                      max_loop_count: %d

                  - id: terminal-done
                    title: Terminal Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, criticInstructionMarker, maxLoopCount);
    }

    private String aiValidationAutoRetryFlowYaml(String flowId, int attempts) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Validation Auto Retry Flow
                description: Validation failure is auto-retried before allow_retry fail-fast
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      Write summary (no mutation will be produced by stub)
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    retry_policy:
                      on_errors:
                        - NODE_VALIDATION_FAILED
                      attempts: %d
                    on_success:
                      transition: terminal
                    on_failure:
                      transition: terminal-fail

                  - id: terminal
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Failure
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, attempts);
    }

    private String aiMissingMutationPolicyDisabledFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Missing Mutation Policy Disabled Flow
                description: Missing required expected_mutation does not fail when flow policy disables it
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: false

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      Produce no mutation
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: terminal
                    on_failure:
                      transition: terminal-fail

                  - id: terminal
                    title: Terminal Success
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Failure
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String commandMissingProducedArtifactGlobPolicyDisabledFlowYaml(String flowId) {
        return commandMissingProducedArtifactGlobFlowYaml(flowId, false);
    }

    private String commandMissingProducedArtifactGlobPolicyEnabledFlowYaml(String flowId) {
        return commandMissingProducedArtifactGlobFlowYaml(flowId, true);
    }

    private String commandMissingProducedArtifactGlobFlowYaml(String flowId, boolean failOnMissingDeclaredOutput) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Command Missing Produced Artifact Glob Policy Disabled Flow
                description: Missing required produced_artifact glob does not fail when flow policy disables it
                status: published
                start_node_id: command-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: %s
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: command-start
                    title: Command Start
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      true
                    produced_artifacts:
                      - scope: project
                        path: reports/*.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: terminal
                    on_failure:
                      transition: terminal-fail

                  - id: terminal
                    title: Terminal Success
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Failure
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, failOnMissingDeclaredOutput);
    }

    private String aiAutoRetryFlowYaml(String flowId, int attempts) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Auto Retry Flow
                description: AI node retries on configured agent errors
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      [[FAIL]] force agent failure
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    retry_policy:
                      on_errors:
                        - AGENT_EXECUTION_FAILED
                        - AGENT_SESSION_RESUME_FAILED
                      attempts: %d
                    on_success:
                      transition: terminal-success
                    on_failure:
                      transition: terminal-fail

                  - id: terminal-success
                    title: Terminal Success
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, attempts);
    }

    private String aiAutoRetryMismatchFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Auto Retry Mismatch Flow
                description: Validation failure must not trigger retry for non-matching on_errors
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      Produce no mutation
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    retry_policy:
                      on_errors:
                        - AGENT_EXECUTION_FAILED
                        - AGENT_SESSION_RESUME_FAILED
                      attempts: 2
                    on_success:
                      transition: terminal-success
                    on_failure:
                      transition: terminal-fail

                  - id: terminal-success
                    title: Terminal Success
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Fail
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String gitOutput(Path workDir, String... command) throws Exception {
        Process process = new ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IllegalStateException("Command failed (" + String.join(" ", command) + "):\n" + output);
        }
        return output;
    }

    private void stubCreatedPullRequest() {
        Mockito.doReturn(new PrResult("https://github.com/example/repo/pull/1", 1))
                .when(scmPrService)
                .createOrFindPullRequest(
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
                );
    }

    // ValidationException — единственный тип, который RunPublishService.createOrFindPullRequest
    // маппит в PublishException(create_pr, PR_CREATION_FAILED); прочие упали бы в PUBLISH_FAILED
    private void stubRejectedPullRequest() {
        Mockito.doThrow(new ValidationException("pull request rejected by scm"))
                .when(scmPrService)
                .createOrFindPullRequest(
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
                );
    }

    /**
     * Ран уже находится в PUBLISH_FAILED к моменту retry, поэтому ждать смены статуса нельзя —
     * ориентир сходимости — шаг последней ошибки публикации.
     */
    private RunEntity waitForPublishErrorStep(UUID runId, String step, Duration timeout) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            RunEntity run = runRepository.findById(runId)
                    .orElseThrow(() -> new IllegalStateException("Run not found: " + runId));
            if (run.getStatus() == RunStatus.PUBLISH_FAILED && step.equals(run.getPublishErrorStep())) {
                return run;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for publish failure", ex);
            }
        }
        RunEntity current = runRepository.findById(runId).orElse(null);
        Assertions.fail("Publish did not fail on step " + step + ", current step="
                + (current == null ? "null" : current.getPublishErrorStep()));
        return null;
    }

    private UUID createPrRunViaApi(String authToken, UUID projectId, String flowCanonicalName, String featureRequest) throws Exception {
        String idempotencyKey = UUID.randomUUID().toString();
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", projectId,
                "flow_canonical_name", flowCanonicalName,
                "feature_request", featureRequest,
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "pr"
        ));
        MvcResult result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + authToken)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("run_id").asText());
        wakeOwnedRun(runId);
        return runId;
    }

    private String runRepositoryValue(UUID runId, String alias, String column) {
        return runRepositoryValue(runId, alias, column, String.class);
    }

    private <T> T runRepositoryValue(UUID runId, String alias, String column, Class<T> type) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM run_repositories WHERE run_id = ? AND alias = ?",
                type,
                runId,
                alias
        );
    }
}
