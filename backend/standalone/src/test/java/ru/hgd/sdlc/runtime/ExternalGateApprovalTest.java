package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalGateApprovalTest extends RuntimeIntegrationTestBase {
    @Autowired AuditTxService audit;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired RunStepService steps;
    @Autowired WorkerRegistrationSession worker;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired OwnedGateInputRepository pending;
    @MockBean RunWakeUseCase wakeups;

    private GateInstanceEntity gate;
    private UUID runId;
    private String key;
    private String other;
    private String system;
    private User approver;
    private final String operation = UUID.randomUUID().toString();

    @BeforeEach
    void openApproval() throws Exception {
        resetRuntimeData();
        var repository = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repository);
        var token = loginAsTestUser();
        var team = createTeam("decisions-" + UUID.randomUUID()).getId();
        var project = createProject(repository, team);
        approver = createTeamUser("po-" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, team);
        var reviewer = createTeamUser("qa-" + UUID.randomUUID(), "test", TeamRole.QA, team);
        var projects = Set.of(project.getId().toString());
        var expires = Instant.now().plusSeconds(600);
        key = keys.createApiKey("K", expires, projects, "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, approver.getId())).plaintext();
        other = keys.createApiKey("R", expires, projects, "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, reviewer.getId())).plaintext();
        system = keys.createApiKey("S", expires, projects, "issuer", ApiKeyActor.system()).plaintext();
        var flow = createPublishedFlow("review-api", FLOW, "implement-change");
        runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Verify content");
        wakeOwnedRun(runId);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
    }

    private JsonNode decide(String token, String action, String id, Object body, int expected) throws Exception {
        var result = mockMvc.perform(post("/api/external/v1/gates/{gateId}/" + action, gate.getId())
                        .header("Authorization", "ApiKey " + token).header("Idempotency-Key", id)
                        .contentType("application/json").content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode card() throws Exception {
        return current("gates/" + gate.getId());
    }

    private JsonNode current(String route) throws Exception {
        var result = mockMvc.perform(get("/api/external/v1/" + route)
                        .header("Authorization", "ApiKey " + key))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    private JsonNode history() throws Exception {
        var stored = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        return objectMapper.readTree(stored.getPayloadJson()).path("worker_commands");
    }

    private void applyPending() {
        var queued = queue.findOwnedRun(worker.identity(), runId).orElseThrow();
        steps.processOwnedTickStep(queued.fence());
        assertThat(pending.pendingGateId(runId)).isEmpty();
    }

    private List<UUID> publishFiles(String secondName) throws Exception {
        var source = executions.findByRunIdOrderByStartedAtAsc(runId).stream()
                .filter(row -> row.getStatus() == NodeExecutionStatus.SUCCEEDED).findFirst().orElseThrow();
        var snapshot = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(gate.getPayloadJson());
        var bindings = snapshot.putArray("execution_context_artifacts");
        var ids = new java.util.ArrayList<UUID>();
        for (String name : List.of("stable", secondName)) {
            var path = tempDir.resolve(name + ".md").toString();
            var value = audit.recordArtifactVersion(runId, source.getId(), source.getNodeId(), name, path,
                    ArtifactScope.RUN, ArtifactKind.PRODUCED, "0".repeat(64), 100L);
            bindings.addObject().put("source_node_id", source.getNodeId()).put("path", path).put("artifact_key", name);
            ids.add(value.getId());
        }
        gate.setPayloadJson(snapshot.toString());
        gate.setOpenedAt(Instant.now());
        gate = gateInstanceRepository.save(gate);
        return ids;
    }

    private Map<String, Object> approve(long version, List<UUID> files) {
        return Map.of("expected_gate_version", version, "reviewed_artifact_version_ids", files, "comment", "LGTM");
    }

    @Test
    void approvalUsesOnlyTheExactVersionsAndReauthorizesReceipts() throws Exception {
        var first = publishFiles("old");
        var previous = card();
        assertThat(previous.at("/approval/artifacts").size()).isEqualTo(2);
        var replacement = publishFiles("new");
        long oldVersion = previous.path("gate_version").longValue();
        long version = card().path("gate_version").longValue();
        assertThat(version).isGreaterThan(oldVersion);
        var current = approve(version, replacement);
        var old = approve(oldVersion, first);
        decide(system, "approve", operation, old, 403);
        decide(other, "approve", operation, current, 403);
        assertThat(decide(key, "approve", operation, old, 409).at("/error/code").textValue())
                .isEqualTo("GATE_VERSION_CONFLICT");
        assertThat(decide(key, "approve", operation, approve(version, first), 409).at("/error/code").textValue())
                .isEqualTo("ARTIFACT_VERSION_MISMATCH");
        decide(key, "approve", operation, approve(version, List.of()), 409);
        decide(key, "approve", operation, Map.of("expected_gate_version", version), 400);
        assertThat(pending.pendingGateId(runId)).isEmpty();
        var response = decide(key, "approve", operation, current, 202).path("data");
        assertThat(response.path("accepted").booleanValue()).isTrue();
        assertThat(response.path("gate_id").textValue()).isEqualTo(gate.getId().toString());
        assertThat(response.path("run_id").textValue()).isEqualTo(runId.toString());
        assertThat(decide(key, "approve", operation, current, 202).path("data")).isEqualTo(response);
        assertThat(decide(key, "approve", UUID.randomUUID().toString(), current, 409).at("/error/code").textValue())
                .isEqualTo("GATE_VERSION_CONFLICT");
        decide(key, "approve", operation, old, 409);
        assertThat(history().size()).isEqualTo(1);
        assertThat(history().toString()).contains(approver.getId().toString(), replacement.get(0).toString(),
                replacement.get(1).toString()).doesNotContain(first.get(1).toString());
        assertThat(card().path("allowed_actions").size()).isZero();
        applyPending();
        assertThat(history().at("/0/status").textValue()).isEqualTo("APPLIED");
        assertThat(card().path("state").textValue()).isEqualTo("APPROVED");
        assertThat(current("runs/" + runId).path("current_node_id").textValue()).isEqualTo("complete");
        assertThat(decide(key, "approve", operation, current, 202).path("data")).isEqualTo(response);
        approver.setTeamRole(TeamRole.QA);
        userRepository.save(approver);
        decide(key, "approve", operation, current, 403);
        assertThat(history().size()).isEqualTo(1);
    }

    @Test
    void rejectsRoleAndActorInjectionAndCommitsAnExplicitDiscardOnlyWhenApplied() throws Exception {
        var request = new java.util.LinkedHashMap<String, Object>();
        request.put("expected_gate_version", gate.getResourceVersion());
        request.put("instruction", "Please update the implementation");
        request.put("keep_changes", false);
        request.put("session_policy", "new_session");
        request.put("reviewed_artifact_version_ids", List.of());
        request.put("actor", "admin");
        decide(key, "request-rework", operation, request, 400);
        request.remove("actor");
        decide(other, "request-rework", operation, request, 403);
        decide(system, "request-rework", operation, request, 403);
        var run = runRepository.findById(runId).orElseThrow();
        var untracked = java.nio.file.Path.of(run.getWorkspaceRoot(), "main", "discard.txt");
        java.nio.file.Files.writeString(untracked, "uncommitted");
        var reply = decide(key, "request-rework", operation, request, 202);
        assertThat(reply.at("/data/accepted").asBoolean()).isTrue();
        assertThat(java.nio.file.Files.exists(untracked)).isTrue();
        assertThat(history().size()).isEqualTo(1);
        applyPending();
        assertThat(history().at("/0/status").textValue()).isEqualTo("APPLIED");
        assertThat(card().path("state").textValue()).isEqualTo("REWORK_REQUESTED");
        assertThat(java.nio.file.Files.exists(untracked)).isFalse();
        assertThat(current("runs/" + runId).path("current_node_id").textValue()).isEqualTo("implement-change");
        assertThat(decide(key, "request-rework", operation, request, 202).path("data")).isEqualTo(reply.path("data"));
    }

    private static final String FLOW = """
                id: review-api
                version: "1.0"
                canonical_name: review-api@1.0
                title: Human Approval Flow
                description: Runtime human approval flow
                status: published
                start_node_id: implement-change
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "review-api" >> README.md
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
                      Review the changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change
                    assignee: PRODUCT_OWNER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
}
