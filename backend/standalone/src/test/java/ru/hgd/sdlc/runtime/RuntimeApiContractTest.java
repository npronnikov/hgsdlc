package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class RuntimeApiContractTest extends RuntimeIntegrationTestBase {
    @Autowired WorkerRegistrationSession worker;
    @Autowired GateChatStore gateChat;
    @Autowired AuthorizationService authorization;
    @SpyBean OwnedRunDispatcher dispatcher;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        awaitWorkerSettingsApplied(worker.identity().workerId());
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void runAndGatePayloadContracts() throws Exception {
        var flow = createPublishedFlow("contract-flow", contractFlowYaml("contract-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Contract baseline");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.project_id").isString())
                .andExpect(jsonPath("$.data.target_branch").value("main"))
                .andExpect(jsonPath("$.data.flow_canonical_name").isString())
                .andExpect(jsonPath("$.data.status").isString())
                .andExpect(jsonPath("$.data.current_node_id").isString())
                .andExpect(jsonPath("$.data.feature_request").isString())
                .andExpect(jsonPath("$.data.failure_snapshot_available").value(false))
                .andExpect(jsonPath("$.data.force_publish_available").doesNotExist())
                .andExpect(jsonPath("$.data.resource_version").isNumber())
                .andExpect(jsonPath("$.data.current_gate.gate_id").isString())
                .andExpect(jsonPath("$.data.current_gate.gate_kind").value("human_approval"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_mode").value("keep"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes_selectable").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_discard_available").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_discard_unavailable_reason").doesNotExist());

        mockMvc.perform(get("/api/runs")
                        .param("limit", "20")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].run_id").isString())
                .andExpect(jsonPath("$.data[0].status").isString())
                .andExpect(jsonPath("$.data[0].failure_snapshot_available").value(false))
                .andExpect(jsonPath("$.data[0].current_gate.gate_id").isString());

        mockMvc.perform(get("/api/runs/{runId}/gates/current", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_id").isString())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.node_execution_id").isString())
                .andExpect(jsonPath("$.data.node_id").isString())
                .andExpect(jsonPath("$.data.gate_kind").value("human_approval"))
                .andExpect(jsonPath("$.data.status").isString())
                .andExpect(jsonPath("$.data.resource_version").isNumber());

        mockMvc.perform(get("/api/gates/inbox")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].gate_id").isString())
                .andExpect(jsonPath("$.data[0].status").isString())
                .andExpect(jsonPath("$.data[0].payload.git_summary").exists())
                .andExpect(jsonPath("$.data[0].payload.rework_mode").value("keep"));

        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_id").isString())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.gate_kind").value("human_approval"))
                .andExpect(jsonPath("$.data.git_changes").isArray())
                .andExpect(jsonPath("$.data.git_summary.files_changed").isNumber())
                .andExpect(jsonPath("$.data.git_summary.status_label").isString())
                .andExpect(jsonPath("$.data.status_label").isString());

        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_id").isString())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.path").value("README.md"))
                .andExpect(jsonPath("$.data.patch").isString())
                .andExpect(jsonPath("$.data.original_content").isString())
                .andExpect(jsonPath("$.data.modified_content").isString());
    }

    @Test
    void gateListExposesChatBacklink() throws Exception {
        var flow = createPublishedFlow("gate-chat-contract-flow", contractFlowYaml("gate-chat-contract-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Gate chat contract");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        mockMvc.perform(get("/api/runs/{runId}/gates", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].gate_id").value(gate.getId().toString()))
                .andExpect(jsonPath("$.data[0].chat_conversation_id").value(nullValue()))
                .andExpect(jsonPath("$.data[0].chat_title").value(nullValue()));

        var actor = userRepository.findByUsername("test").orElseThrow();
        UUID conversationId = gateChat.resolveOwnedConversation(worker.identity(), runRepository.findById(runId).orElseThrow(),
                gate, actor.getId(), () -> authorization.requireGateRespondSnapshot(gate.getId(), actor));
        mockMvc.perform(post("/api/assistant/conversations/{id}/rename", conversationId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "Review the change"))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/runs/{runId}/gates", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].chat_conversation_id").value(conversationId.toString()))
                .andExpect(jsonPath("$.data[0].chat_title").value("Review the change"));

        // Simulate the committed tombstone for this read-projection test. The durable owner
        // deletion path is covered by AssistantCleanupProducerPostgresTest.
        jdbcTemplate.update("UPDATE assistant_conversations SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?",
                conversationId);

        mockMvc.perform(get("/api/runs/{runId}/gates", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].chat_conversation_id").value(nullValue()))
                .andExpect(jsonPath("$.data[0].chat_title").value(nullValue()));
    }

    @Test
    void auditArtifactAndLogPayloadContracts() throws Exception {
        var flow = createPublishedFlow("contract-flow-2", contractFlowYaml("contract-flow-2"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Contract completion");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String approveBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Approved",
                "reviewed_artifact_version_ids", List.of()
        ));
        mockMvc.perform(post("/api/gates/{gateId}/approve", gate.getId())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approveBody))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.command_id").isString())
                .andExpect(jsonPath("$.data.next_run_status").value("queued"))
                .andExpect(jsonPath("$.data.transition").value("on_approve"));

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        MvcResult nodesResult = mockMvc.perform(get("/api/runs/{runId}/nodes", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].node_execution_id").isString())
                .andExpect(jsonPath("$.data[0].run_id").isString())
                .andExpect(jsonPath("$.data[0].node_id").isString())
                .andExpect(jsonPath("$.data[0].node_kind").isString())
                .andExpect(jsonPath("$.data[0].attempt_no").isNumber())
                .andExpect(jsonPath("$.data[0].pre_attempt_sha").isString())
                .andExpect(jsonPath("$.data[0].checkpoint_ref").isString())
                .andReturn();
        JsonNode nodes = parseJson(readBody(nodesResult)).path("data");
        String commandNodeExecutionId = nodes.get(0).path("node_execution_id").asText();

        MvcResult artifactsResult = mockMvc.perform(get("/api/runs/{runId}/artifacts", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].artifact_version_id").isString())
                .andExpect(jsonPath("$.data[0].run_id").isString())
                .andExpect(jsonPath("$.data[0].artifact_key").isString())
                .andExpect(jsonPath("$.data[0].path").isString())
                .andExpect(jsonPath("$.data[0].scope").isString())
                .andExpect(jsonPath("$.data[0].kind").isString())
                .andExpect(jsonPath("$.data[0].version_no").isNumber())
                .andReturn();
        JsonNode artifacts = parseJson(readBody(artifactsResult)).path("data");
        String artifactVersionId = artifacts.get(0).path("artifact_version_id").asText();

        mockMvc.perform(get("/api/runs/{runId}/artifacts/{artifactVersionId}/content", runId, artifactVersionId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.artifact_version_id").isString())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.artifact_key").isString())
                .andExpect(jsonPath("$.data.path").isString())
                .andExpect(jsonPath("$.data.content").isString());

        mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].event_id").isString())
                .andExpect(jsonPath("$.data[0].run_id").isString())
                .andExpect(jsonPath("$.data[0].sequence_no").isNumber())
                .andExpect(jsonPath("$.data[0].event_type").isString())
                .andExpect(jsonPath("$.data[0].actor_type").isString())
                .andExpect(jsonPath("$.data[0].payload").exists());

        // status().isOk() здесь же подтверждает, что /audit/count матчится на
        // литеральный эндпоинт, а не на /audit/{eventId} (count — не UUID).
        mockMvc.perform(get("/api/runs/{runId}/audit/count", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").isNumber());

        mockMvc.perform(get("/api/runs/{runId}/audit/query", runId)
                        .param("limit", "20")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.events").isArray())
                .andExpect(jsonPath("$.data.has_more").isBoolean());

        mockMvc.perform(get("/api/runs/{runId}/nodes/{nodeExecutionId}/log", runId, commandNodeExecutionId)
                        .header("Authorization", "Bearer " + token)
                        .param("offset", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isString())
                .andExpect(jsonPath("$.data.offset").isNumber())
                .andExpect(jsonPath("$.data.running").isBoolean());
    }

    @Test
    void runAndNodeResponsesExposeTokenUsage() throws Exception {
        var flow = createPublishedFlow(
                "token-usage-contract-flow",
                aiTokenUsageFlowYaml("token-usage-contract-flow", "[[TOKEN_USAGE_CODEX]] produce usage"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Token usage contract");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token_usage.known").value(true))
                .andExpect(jsonPath("$.data.token_usage.input_tokens").value(120))
                .andExpect(jsonPath("$.data.token_usage.output_tokens").value(45))
                .andExpect(jsonPath("$.data.token_usage.total_tokens").value(165));

        mockMvc.perform(get("/api/runs/{runId}/nodes", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].token_usage.known").value(true))
                .andExpect(jsonPath("$.data[0].token_usage.total_tokens").value(165));

        MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode events = parseJson(readBody(auditResult)).path("data");
        JsonNode captured = findAuditEvent(events, "token_usage_captured");
        JsonNode payload = captured.path("payload");
        assertNotNull(payload);
        assertTrue(payload.path("usage").isObject());
        assertEquals(120L, payload.path("usage").path("input_tokens").asLong());
        assertEquals(45L, payload.path("usage").path("output_tokens").asLong());
        assertEquals(165L, payload.path("usage").path("total_tokens").asLong());
        assertTrue(payload.path("warnings").isArray());
        assertFalse(payload.has("run_aggregate_known"));
        assertFalse(payload.has("missing_node_executions"));
    }

    @Test
    void runAndNodeResponsesExposeAcpNormalizedTokenUsage() throws Exception {
        var flow = createPublishedFlow(
                "acp-token-usage-contract-flow",
                aiTokenUsageFlowYaml("acp-token-usage-contract-flow", "[[TOKEN_USAGE_ACP]] produce usage"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "ACP token usage contract");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token_usage.known").value(true))
                .andExpect(jsonPath("$.data.token_usage.input_tokens").value(321))
                .andExpect(jsonPath("$.data.token_usage.output_tokens").value(54))
                .andExpect(jsonPath("$.data.token_usage.total_tokens").value(375));

        mockMvc.perform(get("/api/runs/{runId}/nodes", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].token_usage.known").value(true))
                .andExpect(jsonPath("$.data[0].token_usage.total_tokens").value(375));
    }

    @Test
    void reworkDiscardAvailabilityReflectsCheckpointPresence() throws Exception {
        var flow = createPublishedFlow(
                "discard-unavailable-flow",
                discardUnavailableFlowYaml("discard-unavailable-flow"),
                "review-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Checkpoint availability");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current_gate.gate_kind").value("human_approval"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_mode").value("keep"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes_selectable").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_discard_available").value(true));
    }

    @Test
    void reworkDiscardFailsWhenReworkTargetHasNoPreviousAttempt() throws Exception {
        var flow = createPublishedFlow(
                "checkpoint-disabled-flow",
                checkpointDisabledFlowYaml("checkpoint-disabled-flow"),
                "review-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Checkpoint disabled");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        MvcResult runResult = mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current_gate.gate_kind").value("human_approval"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_mode").value("keep"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes_selectable").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_discard_available").value(true))
                .andReturn();
        JsonNode runJson = parseJson(readBody(runResult)).path("data");
        JsonNode currentGate = runJson.path("current_gate");

        String reworkBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", currentGate.path("resource_version").asLong(),
                "comment", "Please update implementation",
                "instruction", "Refine implementation details",
                "keep_changes", false,
                "session_policy", "new_session",
                "reviewed_artifact_version_ids", List.of()
        ));
        mockMvc.perform(post("/api/gates/{gateId}/request-rework", currentGate.path("gate_id").asText())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reworkBody))
                .andExpect(status().isConflict());
    }

    @Test
    void humanInputGateSupportsReworkContracts() throws Exception {
        var flow = createPublishedFlow(
                "input-rework-contract-flow",
                humanInputReworkContractFlowYaml("input-rework-contract-flow"),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Human input rework contract");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        MvcResult runResult = mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current_gate.gate_kind").value("human_input"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_mode").value("keep"))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_keep_changes_selectable").value(true))
                .andExpect(jsonPath("$.data.current_gate.payload.rework_discard_available").value(true))
                .andReturn();
        JsonNode runJson = parseJson(readBody(runResult)).path("data");
        JsonNode currentGate = runJson.path("current_gate");

        String reworkBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", currentGate.path("resource_version").asLong(),
                "comment", "Need regenerated questions",
                "instruction", "Regenerate and expand questionnaire",
                "keep_changes", false,
                "session_policy", "new_session",
                "reviewed_artifact_version_ids", List.of()
        ));
        mockMvc.perform(post("/api/gates/{gateId}/request-rework", currentGate.path("gate_id").asText())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reworkBody))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.command_id").isString())
                .andExpect(jsonPath("$.data.next_run_status").value("queued"))
                .andExpect(jsonPath("$.data.transition").value("on_rework"));
    }

    @Test
    void retryRunEndpointReturns200ForFailedAiAgentExecution() throws Exception {
        var flow = createPublishedFlow(
                "retry-contract-flow",
                aiAgentFailureFlowYaml("retry-contract-flow"),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Retry contract");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
        clearInvocations(dispatcher);
        doReturn(true).when(dispatcher).wake(worker.identity(), runId);

        mockMvc.perform(post("/api/runs/{runId}/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.status").value("queued"))
                .andExpect(jsonPath("$.data.resource_version").isNumber());
        verify(dispatcher).wake(worker.identity(), runId);
        assertEquals(RunStatus.QUEUED, runRepository.findStatusById(runId).orElseThrow());
        wakeOwnedRun(runId);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);
    }

    @Test
    void giveUpEndpointIsNotExposed() throws Exception {
        mockMvc.perform(post("/api/runs/{runId}/give-up", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void retryAiValidationReturns409WhenRunNotFailed() throws Exception {
        var flow = createPublishedFlow(
                "retry-reject-flow",
                terminalOnlyFlowYaml("retry-reject-flow"),
                "complete"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Retry reject contract");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(post("/api/runs/{runId}/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
    }

    @Test
    void listDebugRunsReturnsOnlyDebugRunsAndRespectsLimit() throws Exception {
        var flow = createPublishedFlow("debug-contract-flow", terminalOnlyFlowYaml("debug-contract-flow"), "complete");
        UUID firstDebugRun = createDebugRunViaApi(token, project.getId(), flow.getCanonicalName(), "Debug run #1");
        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondDebugRun = createDebugRunViaApi(token, secondProject.getId(), flow.getCanonicalName(), "Debug run #2");
        Project thirdProject = createProject(projectRepoUrl(project));
        createRunViaApi(token, thirdProject.getId(), flow.getCanonicalName(), "Regular run");

        MvcResult listResult = mockMvc.perform(get("/api/runs/debug")
                        .param("canonicalName", flow.getCanonicalName())
                        .param("limit", "10")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode runs = parseJson(readBody(listResult)).path("data");
        assertEquals(2, runs.size());
        for (JsonNode run : runs) {
            assertTrue(run.path("debug_mode").asBoolean());
        }
        List<String> runIds = List.of(
                runs.get(0).path("run_id").asText(),
                runs.get(1).path("run_id").asText()
        );
        assertTrue(runIds.contains(firstDebugRun.toString()));
        assertTrue(runIds.contains(secondDebugRun.toString()));
        assertEquals(RunGateMode.REQUIRE_ALL_GATES, runRepository.findById(firstDebugRun).orElseThrow().getGateMode());
        assertEquals(RunGateMode.REQUIRE_ALL_GATES, runRepository.findById(secondDebugRun).orElseThrow().getGateMode());

        mockMvc.perform(get("/api/runs/debug")
                        .param("canonicalName", flow.getCanonicalName())
                        .param("limit", "1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].debug_mode").value(true));
    }

    @Test
    void createRunAcceptsRequirePoGatesOnly() throws Exception {
        var flow = createPublishedFlow("gate-mode-contract-flow", terminalOnlyFlowYaml("gate-mode-contract-flow"), "complete");

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Gate mode require PO only contract",
                "isolated_attempt_sessions",
                "require_po_gates_only"
        );
        assertEquals(RunGateMode.REQUIRE_PO_GATES_ONLY, runRepository.findById(runId).orElseThrow().getGateMode());
    }

    @Test
    void createRunDefaultsGateModeToRequireAll() throws Exception {
        var flow = createPublishedFlow("gate-mode-default-contract-flow", terminalOnlyFlowYaml("gate-mode-default-contract-flow"), "complete");

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Gate mode default contract",
                "isolated_attempt_sessions",
                null
        );
        assertEquals(RunGateMode.REQUIRE_ALL_GATES, runRepository.findById(runId).orElseThrow().getGateMode());
    }

    @Test
    void runCreateRequestContractDoesNotExposeLaunchSourceField() {
        List<String> componentNames = List.of(RunCreationController.RunCreateRequest.class.getRecordComponents()).stream()
                .map(component -> component.getName())
                .toList();

        assertTrue(componentNames.contains("projectId"));
        assertFalse(componentNames.contains("launchSource"));
    }

    @Test
    void projectRunCreateRequestContractOmitsProjectIdAndLaunchSourceFields() {
        List<String> componentNames = List.of(RunCreationController.ProjectRunCreateRequest.class.getRecordComponents()).stream()
                .map(component -> component.getName())
                .toList();

        assertFalse(componentNames.contains("projectId"));
        assertFalse(componentNames.contains("launchSource"));
    }

    @Test
    void createRunWithRequiredEnvSucceedsContract() throws Exception {
        var flow = createPublishedFlow("env-contract-flow", aiEnvFlowYaml("env-contract-flow"), "ai-step");

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Env success contract",
                "isolated_attempt_sessions",
                null,
                Map.of("ticket", "ABC-1", "team", "core")
        );

        assertTrue(runRepository.findById(runId).orElseThrow().getEnvironmentJson().contains("ticket"));
    }

    @Test
    void createRunRequiresIdempotencyHeader() throws Exception {
        var flow = createPublishedFlow("idempotency-header-flow", terminalOnlyFlowYaml("idempotency-header-flow"), "complete");
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Missing idempotency header",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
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

    private String aiAgentFailureFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Agent Failure Flow
                description: AI node fails with agent execution error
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

    private String aiEnvFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Contract Env Flow
                description: Runtime contract env validation flow
                status: published
                start_node_id: ai-step
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-step
                    title: AI Step
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      Use ${env.ticket} for ${env["team"]}.
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String contractFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Contract Flow
                description: Runtime contract flow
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
                      echo "contract line" >> README.md
                    produced_artifacts:
                      - scope: run
                        path: summary.md
                        required: true
                        modifiable: true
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
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String aiTokenUsageFlowYaml(String flowId, String instruction) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Token Usage Contract Flow
                description: Runtime token usage response contract flow
                status: published
                start_node_id: implement-change
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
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
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, instruction);
    }

    private String discardUnavailableFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Discard Availability Flow
                description: Runtime discard availability contract flow
                status: published
                start_node_id: review-change
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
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
                    assignee: TEAM_MEMBER

                  - id: implement-change
                    title: Implement
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "implement change" >> README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String checkpointDisabledFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Checkpoint Disabled Flow
                description: Runtime keep-mode contract when checkpoint is disabled
                status: published
                start_node_id: review-change
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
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
                    assignee: TEAM_MEMBER

                  - id: implement-change
                    title: Implement
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "implement change" >> README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private JsonNode findAuditEvent(JsonNode events, String eventType) {
        for (JsonNode event : events) {
            if (eventType.equals(event.path("event_type").asText())) {
                return event;
            }
        }
        throw new AssertionError("Expected event not found: " + eventType);
    }

    private String humanInputReworkContractFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Rework Contract Flow
                description: Runtime human input rework contract flow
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
                      echo "contract marker" >> README.md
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
                """.formatted(flowId, flowId);
    }

    private UUID createDebugRunViaApi(String authToken, UUID projectId, String flowCanonicalName, String featureRequest) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", projectId,
                "target_branch", "main",
                "flow_canonical_name", flowCanonicalName,
                "feature_request", featureRequest,
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "gate_mode", "require_all_gates",
                "debug_mode", true
        ));
        MvcResult result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + authToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("run_id").asText());
    }
}
