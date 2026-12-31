package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Set;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalGateReadTest extends RuntimeIntegrationTestBase {
    private static final String MARKER = "{\"human_approval_contract\":\"role_review_v1\"}";
    private static final String FLOW = """
            {"nodes":[{"id":"approval","node_kind":"human_approval","assignee":"PRODUCT_OWNER",
            "reviewers":["QA","SA"],"on_approve":{"transition":"done"},"on_rework":{"transition":"work"}},
            {"id":"done","node_kind":"command"},{"id":"work","node_kind":"command"}]}
            """;

    private static final String INPUT = """
            {"nodes":[{"id":"input","type":"human_input","allowed_roles":["DEV"],
              "on_submit":{"transition":"done"},"on_rework":{"transition":"done"}},
              {"id":"done","type":"terminal"}]}
            """;
    private static final String QUESTION = """
            {"nodes":[{"id":"question","type":"ai","clarification":{"enabled":true,"assignee":"DEV"}}]}
            """;
    private static final String INPUT_PAYLOAD = """
            {"human_input_artifacts":[{"artifact_key":"spec","scope":"run","path":"spec.md",
              "source_path":"/private/report.md","workspace_path":"/private/checkout"}]}
            """;

    @Autowired AuditTxService audit;
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired ExecutionNodeExecutionRepository executions;
    private UUID project;
    private UUID other;
    private User approver;
    private String assignee;
    private String reader;
    private String observer;
    private String system;

    @BeforeEach
    void configureKeys() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        var team = createTeam("external-inbox-" + UUID.randomUUID()).getId();
        project = createProject("https://example.invalid/a.git", team).getId();
        other = createProject("https://example.invalid/b.git", team).getId();
        reader = key(createTeamUser("dev-" + UUID.randomUUID(), "test", TeamRole.DEV, team), project);
        approver = createTeamUser("po-" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, team);
        assignee = key(approver, project);
        observer = key(createTeamUser("qa-" + UUID.randomUUID(), "test", TeamRole.QA, team), project);
        system = keys.createApiKey("S", Instant.now().plusSeconds(600), Set.of(project.toString()), "issuer",
                ApiKeyActor.system()).plaintext();
    }

    private String key(User actor, UUID projectId) {
        return keys.createApiKey("K", Instant.now().plusSeconds(600), Set.of(projectId.toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId())).plaintext();
    }

    private GateInstanceEntity fixture(UUID projectId, GateKind kind) {
        var node = switch (kind) {
            case HUMAN_INPUT -> "input";
            case AI_CLARIFICATION -> "question";
            case HUMAN_APPROVAL -> "approval";
        };
        var flow = switch (kind) {
            case HUMAN_INPUT -> INPUT;
            case AI_CLARIFICATION -> QUESTION;
            case HUMAN_APPROVAL -> FLOW;
        };
        boolean approval = kind == GateKind.HUMAN_APPROVAL;
        boolean question = kind == GateKind.AI_CLARIFICATION;
        var payload = switch (kind) {
            case HUMAN_APPROVAL -> MARKER;
            case HUMAN_INPUT -> INPUT_PAYLOAD;
            case AI_CLARIFICATION -> """
                    {"original_form":{"kind":"human-form","version":"1","title":"Retry?",
                     "fields":[{"id":"retry","type":"text","required":true,"label":"Retry","value":null}]},
                     "summary":{"private":"DO_NOT_EXPOSE"}}
                    """;
        };
        var run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .targetBranch("main").flowCanonicalName("gate@1.0").flowSnapshotJson(flow)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).checkpointMode("PER_ATTEMPT").launchParamsJson(MARKER)
                .status(RunStatus.WAITING_GATE).currentNodeId(node).featureRequest("read")
                .workspaceRoot(tempDir.toString()).createdBy("test").createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId(node).nodeKind(question ? "ai" : kind.name().toLowerCase(java.util.Locale.ROOT)).attemptNo(1)
                .agentSessionId(question ? "session" : null).status(NodeExecutionStatus.WAITING_GATE)
                .currentLine(true).startedAt(Instant.now()).build());
        return gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId(node).gateKind(kind).clarificationTurn(question ? 2 : null)
                .assigneeRole(approval ? "PRODUCT_OWNER" : "DEV")
                .status(approval ? GateStatus.AWAITING_ASSIGNEE_DECISION : GateStatus.AWAITING_INPUT)
                .payloadJson(payload).openedAt(Instant.now()).build());
    }

    private JsonNode read(String key, String path, int expected) throws Exception {
        var response = mockMvc.perform(get("/api/external/v1/gates/" + path)
                .header("Authorization", "ApiKey " + key)).andExpect(status().is(expected)).andReturn().getResponse();
        return objectMapper.readTree(response.getContentAsByteArray()).path("data");
    }

    @Test
    void inboxFiltersAssignmentsAndKeyScopeBeforePaging() throws Exception {
        var hidden = fixture(other, GateKind.HUMAN_INPUT);
        var input = fixture(project, GateKind.HUMAN_INPUT);
        var page = read(reader, "inbox?limit=1", 200);
        assertThat(page.at("/items/0/gate_id").textValue()).isEqualTo(input.getId().toString());
        assertThat(page.path("next_cursor").isNull()).isTrue();
        assertThat(read(observer, "inbox", 200).path("items").size()).isZero();
        read(reader, hidden.getId().toString(), 404);
        read(reader, "inbox?project_id=" + other, 404);
        assertThat(read(reader, "inbox?project_id=" + project, 200).path("items").size()).isEqualTo(1);
        read(system, "inbox", 403);
        read(system, input.getId().toString(), 403);
        var second = fixture(project, GateKind.HUMAN_INPUT);
        var cursor = read(reader, "inbox?limit=1", 200).path("next_cursor").textValue();
        assertThat(cursor).isNotBlank();
        var last = read(reader, "inbox?limit=1&cursor=" + cursor, 200);
        assertThat(last.at("/items/0/gate_id").textValue()).isEqualTo(second.getId().toString());
        read(reader, "inbox?cursor=" + cursor + "&project_id=" + project, 400);
    }

    @Test
    void inputUsesTheProjectRolesAndOnlyThePublicContract() throws Exception {
        var gate = fixture(project, GateKind.HUMAN_INPUT);
        var card = read(reader, gate.getId().toString(), 200);
        assertThat(card.path("assigned_role").textValue()).isEqualTo("DEV");
        assertThat(card.path("gate_version").longValue()).isEqualTo(gate.getResourceVersion());
        assertThat(card.path("gate_kind").asText()).isEqualTo("HUMAN_INPUT");
        assertThat(card.path("node_execution_id").asText()).isEqualTo(gate.getNodeExecutionId().toString());
        assertThat(card.at("/input/contracts/0/path").asText()).isEqualTo("spec.md");
        assertThat(card.at("/input/permissions/can_submit").asBoolean()).isTrue();
        assertThat(card.path("allowed_actions").toString()).contains("submit_input");
        assertThat(card.toString()).doesNotContain("/private", "source_path", "workspace_path", "payload_json");
        var otherRole = read(observer, gate.getId().toString(), 200);
        assertThat(otherRole.path("allowed_actions").toString()).doesNotContain("submit_input", "request_rework");
        assertThat(otherRole.at("/input/contracts").size()).isZero();
    }

    @Test
    void clarificationShowsTheCurrentFormAndTurnWithoutInternalSummary() throws Exception {
        var gate = fixture(project, GateKind.AI_CLARIFICATION);
        var card = read(reader, gate.getId().toString(), 200);
        assertThat(card.at("/clarification/original_form/fields/0/id").asText()).isEqualTo("retry");
        assertThat(card.at("/clarification/turn_no").intValue()).isEqualTo(2);
        assertThat(card.at("/clarification/can_answer").asBoolean()).isTrue();
        assertThat(card.path("allowed_actions").toString()).contains("answer_clarification");
        assertThat(card.toString()).doesNotContain("DO_NOT_EXPOSE");
    }

    @Test
    void reviewSlotsFollowTheActualReviewCycleAndTheCurrentMember() throws Exception {
        var gate = fixture(project, GateKind.HUMAN_APPROVAL);
        var key = UUID.randomUUID().toString();
        var body = java.util.Map.of("expected_gate_version", gate.getResourceVersion(),
                "initial_verdict", "APPROVE", "comment", "review", "client_request_id", key);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/runtime/gates/{id}/start-review", gate.getId())
                        .header("Authorization", "Bearer " + login(approver.getUsername(), "test"))
                        .header("Idempotency-Key", key).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().isOk());
        var reviewer = read(observer, gate.getId().toString(), 200);
        assertThat(reviewer.path("allowed_actions").toString()).contains("submit_review_decision");
        assertThat(reviewer.at("/approval/permissions/reviewer_role").asText()).isEqualTo("QA");
        assertThat(reviewer.at("/approval/review/slots").size()).isEqualTo(2);
        assertThat(reviewer.at("/approval/review/cycle_version").isIntegralNumber()).isTrue();
        for (var slot : reviewer.at("/approval/review/slots")) {
            assertThat(slot.path("slot_version").isIntegralNumber()).isTrue();
            assertThat(slot.path("reviewer_role").asText()).isIn("QA", "SA");
        }
        assertThat(reviewer.toString()).doesNotContain("payload_json", "initiated_by", "worker_commands");
        assertThat(read(assignee, gate.getId().toString(), 200).path("allowed_actions").toString())
                .doesNotContain("approve", "submit_review_decision");
        approver.setTeamId(createTeam("moved-" + UUID.randomUUID()).getId());
        userRepository.save(approver);
        read(assignee, gate.getId().toString(), 404);
    }

    @Test
    void approvalUsesLiveRoleAndTheSelectedOpeningEvenAfterReentry() throws Exception {
        var gate = fixture(project, GateKind.HUMAN_APPROVAL);
        var producer = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(gate.getRunId())
                .nodeId("work").nodeKind("command").attemptNo(1).currentLine(true).status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now().minusSeconds(10)).finishedAt(Instant.now().minusSeconds(5)).build());
        var path = tempDir.resolve("private").resolve("read me.md").toString();
        var selected = audit.recordArtifactVersion(gate.getRunId(), producer.getId(), "work", "report",
                path, ArtifactScope.RUN, ArtifactKind.PRODUCED, "0".repeat(64), 100L);
        audit.recordArtifactVersion(gate.getRunId(), producer.getId(), "work", "unlisted",
                tempDir.resolve("hidden.md").toString(), ArtifactScope.RUN, ArtifactKind.PRODUCED, "1".repeat(64), 100L);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(MARKER);
        payload.put("input_artifact_key", selected.getArtifactKey());
        payload.put("input_artifact_version_id", selected.getId().toString());
        payload.put("input_artifact_path", path);
        gate.setPayloadJson(payload.toString());
        gate.setOpenedAt(Instant.now());
        gate = gateInstanceRepository.save(gate);
        var card = read(assignee, gate.getId().toString(), 200);
        assertThat(card.at("/approval/artifacts").size()).isEqualTo(1);
        assertThat(card.at("/approval/artifacts/0/artifact_key").textValue()).isEqualTo("report");
        assertThat(card.at("/approval/artifacts/0/artifact_version_id").textValue()).isEqualTo(selected.getId().toString());
        assertThat(card.at("/approval/artifacts/0/filename").textValue()).isEqualTo("read me.md");
        assertThat(card.at("/approval/artifacts/0/node_execution_id").textValue()).isEqualTo(producer.getId().toString());
        assertThat(card.toString()).doesNotContain("private", "hidden.md", "workspace_root", "input_artifact_path");
        assertThat(card.at("/approval/review").isNull()).isTrue();
        assertThat(card.at("/approval/discussion_version").asText()).hasSize(64);
        assertThat(card.path("allowed_actions").toString()).contains("approve", "start_review");
        assertThat(read(reader, gate.getId().toString(), 200).path("allowed_actions").toString())
                .doesNotContain("approve", "start_review");
        gate.setStatus(GateStatus.APPROVED);
        gate.setClosedAt(Instant.now());
        gateInstanceRepository.save(gate);
        var reopened = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(gate.getRunId())
                .nodeId(gate.getNodeId()).nodeExecutionId(gate.getNodeExecutionId()).gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION).assigneeRole(gate.getAssigneeRole())
                .openedAt(Instant.now()).payloadJson(MARKER).build());
        var closed = read(assignee, gate.getId().toString(), 200);
        assertThat(closed.path("gate_id").textValue()).isEqualTo(gate.getId().toString());
        assertThat(closed.at("/approval/final_decision/verdict").textValue()).isEqualTo("APPROVE");
        assertThat(closed.path("allowed_actions").size()).isZero();
        assertThat(closed.at("/approval/artifacts").size()).isZero();
        assertThat(read(assignee, reopened.getId().toString(), 200).path("allowed_actions").size()).isPositive();
    }
}
