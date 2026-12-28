package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateApprovalApplier;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import java.time.Instant;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real HTTP/security, H2 receipts and role policies; executor dispatch is counted at its boundary. */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class GateReviewControllerTest extends RuntimeIntegrationTestBase {
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired GateReviewCycleRepository cycles;
    @Autowired GateReviewSlotRepository slots;
    @Autowired GateReviewCommentRepository comments;
    @Autowired ru.hgd.sdlc.application.execution.service.GateReviewCommentService commentService;
    @Autowired RunRepositoryRepository repositories;
    @SpyBean RunWakeUseCase wakeup;
    @Autowired OwnedGateApprovalApplier ownerApproval;
    @Autowired WorkerRegistrationSession worker;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired CheckpointService checkpoints;
    @Autowired AuditTxService audit;
    @Autowired IdempotencyRepository receiptRepository;
    @SpyBean ru.hgd.sdlc.application.execution.support.GateApproveCommitService commits;
    GateInstanceEntity gate;
    RunEntity run;
    UUID teamId;
    User po;
    String poToken;
    String qaToken;
    static final String MARKER = "{\"human_approval_contract\":\"role_review_v1\"}";
    static final String FLOW = """
            {"nodes":[{"id":"approval","node_kind":"human_approval","assignee":"PRODUCT_OWNER",
            "reviewers":["QA","SA"],"on_approve":{"transition":"done"},"on_rework":{"transition":"work"}},
            {"id":"done","node_kind":"command"},{"id":"work","node_kind":"command"}]}
            """;

    @BeforeEach void setup() throws Exception {
        reset(wakeup);
        reset(commits);
        resetRuntimeData();
        clearInvocations(wakeup);
        doNothing().when(wakeup).wakeAfterCommit(any());
        configureRuntime(tempDir, null);
        teamId = createTeam("http-review").getId();
        var project = createProject("file:///unused", teamId);
        po = createTeamUser("po" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, teamId);
        poToken = login(po.getUsername(), "test");
        qaToken = token(TeamRole.QA, teamId);
        run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("review@1.0").flowSnapshotJson(FLOW)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).checkpointMode("PER_ATTEMPT").launchParamsJson(MARKER)
                .status(RunStatus.WAITING_GATE).currentNodeId("approval").featureRequest("review")
                .workspaceRoot(tempDir.toString()).createdBy("test").createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("approval").nodeKind("human_approval").attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE).currentLine(true).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("PRODUCT_OWNER").status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\",\"reviewers\":[\"QA\",\"SA\"]}")
                .openedAt(Instant.now()).build());
    }

    @Test void productOwnerSeesWaitingRoleButCannotReadAnotherRolesGate() throws Exception {
        useTypeOnlyDeveloperApproval();

        var summary = data(mockMvc.perform(get("/api/runs/{id}", run.getId())
                .header("Authorization", "Bearer " + poToken)).andReturn()).path("current_gate");
        assertFalse(summary.required("can_open").asBoolean());
        assertEquals("DEV", summary.required("waiting_roles").get(0).asText());
        assertTrue(summary.path("payload").isNull());
        for (String endpoint : List.of("review", "review-comments")) {
            assertEquals(403, read(poToken, endpoint).getResponse().getStatus(), endpoint);
        }
        for (String endpoint : List.of("changes", "diff", "chat")) {
            assertEquals(403, readGateCode(poToken, endpoint).getResponse().getStatus(), endpoint);
        }
        assertEquals(200, read(qaToken, "review").getResponse().getStatus());
    }

    @Test void selectedGateReadUsesSnakeCasePermissionsAndSnapshotReviewers() throws Exception {
        var state = read(qaToken, "review");
        assertEquals(200, state.getResponse().getStatus());
        var data = data(state);
        assertEquals(gate.getId().toString(), data.path("gate").path("id").asText());
        assertEquals(run.getId().toString(), data.path("run_id").asText());
        assertEquals("AWAITING_ASSIGNEE_DECISION", data.path("phase").asText());
        assertFalse(data.path("permissions").path("can_approve").asBoolean());
        assertFalse(data.path("permissions").path("can_review_decide").asBoolean());
        assertFalse(data.path("permissions").path("can_takeover").asBoolean());
        var assignee = data(read(poToken, "review"));
        assertTrue(assignee.path("permissions").path("can_start_review").asBoolean());
        assertTrue(assignee.path("permissions").path("can_approve").asBoolean());
        assertTrue(assignee.path("permissions").path("can_comment").asBoolean());
        assertFalse(assignee.required("rework_resume_available").booleanValue());
        assertEquals(0, assignee.path("comment_summary").path("count").asInt());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void reworkResumeUsesTheSessionOfTheActiveSuccessfulTargetAttempt() throws Exception {
        var snapshot = objectMapper.readTree(FLOW);
        ((ObjectNode) snapshot.path("nodes").get(2)).put("node_kind", "ai");
        run.setFlowSnapshotJson(objectMapper.writeValueAsString(snapshot));
        run.setCheckpointMode("PER_ATTEMPT");
        run = runRepository.save(run);

        executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("work").nodeKind("ai").attemptNo(1).currentLine(false)
                .status(NodeExecutionStatus.SUCCEEDED).startedAt(Instant.now()).agentSessionId("superseded").build());
        var active = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("work").nodeKind("ai").attemptNo(2).currentLine(true)
                .status(NodeExecutionStatus.SUCCEEDED).startedAt(Instant.now()).build());
        assertFalse(data(read(poToken, "review")).required("rework_resume_available").booleanValue());

        active.setAgentSessionId("active-session");
        executions.save(active);
        assertTrue(data(read(poToken, "review")).required("rework_resume_available").booleanValue());
        assertFalse(data(read(qaToken, "review")).required("rework_resume_available").booleanValue());

        run.setDebugNewSessionPending(true);
        runRepository.save(run);
        assertFalse(data(read(poToken, "review")).required("rework_resume_available").booleanValue());
    }

    @Test void reviewWithoutAReworkRouteHasNoSessionToResume() throws Exception {
        var snapshot = objectMapper.readTree(FLOW);
        ((ObjectNode) snapshot.path("nodes").get(0)).remove("on_rework");
        run.setFlowSnapshotJson(objectMapper.writeValueAsString(snapshot));
        runRepository.save(run);
        assertFalse(data(read(poToken, "review")).required("rework_resume_available").booleanValue());
    }

    @Test void initialReadIncludesCurrentProjectTeamProfileNamesWithoutClaimingRoles() throws Exception {
        po.setDisplayName("Иван Петров"); userRepository.save(po);
        var qa = createTeamUser("named-qa-" + UUID.randomUUID(), "test", TeamRole.QA, teamId);
        qa.setDisplayName("Анна Смирнова"); userRepository.save(qa);
        var disabled = createTeamUser("disabled-qa-" + UUID.randomUUID(), "test", TeamRole.QA, teamId);
        disabled.setEnabled(false); userRepository.save(disabled);
        var foreign = createTeamUser("foreign-qa-" + UUID.randomUUID(), "test", TeamRole.QA, createTeam("other-review-team").getId());
        var unrelated = createTeamUser("unrelated-dev-" + UUID.randomUUID(), "test", TeamRole.DEV, teamId);
        var candidates = data(read(poToken, "review")).path("role_candidates");
        assertTrue(candidates.isArray());
        var byId = new HashMap<String, JsonNode>();
        candidates.forEach(person -> byId.put(person.path("user_id").asText(), person));
        assertEquals("Иван Петров", byId.get(po.getId().toString()).path("display_name").asText());
        assertEquals("Анна Смирнова", byId.get(qa.getId().toString()).path("display_name").asText());
        assertEquals("QA", byId.get(qa.getId().toString()).path("role").asText());
        assertFalse(byId.containsKey(disabled.getId().toString()));
        assertFalse(byId.containsKey(foreign.getId().toString()));
        assertFalse(byId.containsKey(unrelated.getId().toString()));
        qa.setDisplayName("Анна Петрова"); userRepository.save(qa);
        var renamed = data(read(poToken, "review")).path("role_candidates");
        assertTrue(java.util.stream.StreamSupport.stream(renamed.spliterator(), false)
                .anyMatch(person -> qa.getId().toString().equals(person.path("user_id").asText())
                        && "Анна Петрова".equals(person.path("display_name").asText())));
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void directClosedDecisionResolvesItsActualProfileAfterTeamMoveAndDisable() throws Exception {
        createTeamUser("other-po-" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, teamId);
        gate.setStatus(GateStatus.APPROVED); gate.setClosedAt(Instant.now());
        gate.setPayloadJson(objectMapper.writeValueAsString(Map.of("human_approval_contract", "role_review_v1",
                "decision_actor_type", "HUMAN", "decision_actor_id", po.getUsername())));
        gateInstanceRepository.save(gate);
        po.setDisplayName("Фактический участник"); po.setEnabled(false);
        po.setTeamId(createTeam("former-assignee-team").getId()); userRepository.save(po);
        var result = data(read(qaToken, "review"));
        assertEquals("Фактический участник", result.path("final_decision").path("actor_display_name").asText());
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
    }

    @Test void startReplayPreservesAcknowledgmentBeforeStaleChecksAndRejectsChangedPayload() throws Exception {
        var key = UUID.randomUUID();
        var body = startBody(key);
        var first = write(poToken, "start-review", body, key.toString());
        assertEquals(200, first.getResponse().getStatus());
        assertEquals("REVIEW_IN_PROGRESS", data(first).path("phase").asText());
        assertEquals(2, data(first).path("slots").size());
        assertFalse(data(first).path("cycle").has("initial_decision_payload_json"));
        assertFalse(data(first).has("gateId"));
        assertTrue(data(first).path("cycle").has("started_at"));
        assertEquals(po.getId().toString(), data(first).path("cycle").path("initiated_by_user_id").asText());
        assertEquals(data(first), data(write(poToken, "start-review", body, null)));
        body.put("comment", "changed");
        assertEquals(409, write(poToken, "start-review", body, null).getResponse().getStatus());
        assertEquals(1, cycles.findByGateId(gate.getId()).stream().count());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void reviewerDecisionAdvancesVersionClaimsServerActorAndDeniesOtherOwner() throws Exception {
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        var permissions = data(read(qaToken, "review")).path("permissions");
        assertTrue(permissions.path("can_review_decide").asBoolean());
        assertTrue(permissions.path("can_comment").asBoolean());
        assertEquals("QA", permissions.path("reviewer_role").asText());
        var body = decisionBody(0, "QA", "REWORK", UUID.randomUUID());
        var first = write(qaToken, "review-decision", body, null);
        assertEquals(200, first.getResponse().getStatus());
        assertEquals("REVIEW_IN_PROGRESS", data(first).path("phase").asText());
        assertTrue(data(first).path("cycle").path("version").asLong() > 0);
        assertEquals("REWORK_REQUESTED", data(first).path("slots").get(0).path("status").asText());
        var afterVerdict = data(read(qaToken, "review")).path("permissions");
        assertFalse(afterVerdict.path("can_review_decide").asBoolean());
        assertTrue(afterVerdict.path("can_comment").asBoolean());
        assertEquals(data(first), data(write(qaToken, "review-decision", body, null)));
        var other = token(TeamRole.QA, teamId);
        var next = decisionBody(cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion(), "QA", "APPROVE", UUID.randomUUID());
        assertEquals(403, write(other, "review-decision", next, null).getResponse().getStatus());
        assertFalse(data(read(other, "review")).path("permissions").path("can_review_decide").asBoolean());
        assertTrue(data(read(other, "review")).path("permissions").path("can_comment").asBoolean());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void malformedCommandsAndHeadersAre400WithoutMutations() throws Exception {
        var invalidInitial = startBody(UUID.randomUUID());
        invalidInitial.put("initial_verdict", "NEEDS_CHANGES");
        assertEquals(400, write(poToken, "start-review", invalidInitial, null).getResponse().getStatus());
        assertEquals(400, write(qaToken, "review-decision", decisionBody(0, "QA", "CANCEL", UUID.randomUUID()), null)
                .getResponse().getStatus());
        for (var bad : List.of("not-a-uuid", "1-1-1-1-1")) {
            var body = startBody(UUID.randomUUID()); body.put("client_request_id", bad);
            assertEquals(400, write(poToken, "start-review", body, null).getResponse().getStatus());
        }
        assertEquals(400, write(poToken, "start-review", startBody(UUID.randomUUID()), UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(400, write(poToken, "start-review", startBody(UUID.randomUUID()), "broken").getResponse().getStatus());
        assertEquals(400, write(qaToken, "review-decision", decisionBody(0, "ADMIN", "APPROVE", UUID.randomUUID()), null).getResponse().getStatus());
        var extra = decisionBody(0, "QA", "REWORK", UUID.randomUUID()); extra.put("keep_changes", true);
        assertEquals(400, write(qaToken, "review-decision", extra, null).getResponse().getStatus());
        assertEquals(400, write(poToken, "review-comments", Map.of("client_request_id", UUID.randomUUID()), null).getResponse().getStatus());
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
        assertTrue(comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).isEmpty());
    }

    @Test void assigneeAndOperatorCannotCloseOrTakeOverActiveReview() throws Exception {
        prepareGit();
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        var before = data(read(poToken, "review"));
        for (String token : List.of(poToken, loginAsAdmin())) {
            long version = before.path("gate_version").asLong();
            assertEquals(409, write(token, "approve", Map.of("expected_gate_version", version),
                    UUID.randomUUID().toString()).getResponse().getStatus());
            assertEquals(409, write(token, "request-rework", Map.of("expected_gate_version", version,
                    "instruction", "repair", "keep_changes", true, "session_policy", "new_session"),
                    UUID.randomUUID().toString()).getResponse().getStatus());
            assertEquals(409, mockMvc.perform(post("/api/gates/{id}/takeover/start", gate.getId())
                    .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("expected_gate_version", version, "takeover_mode", "local"))))
                    .andReturn().getResponse().getStatus());
        }
        assertEquals(before, data(read(poToken, "review")));
        verify(wakeup, never()).wakeAfterCommit(any());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
    }

    @Test void mutationAccessIs403ForKnownForeignGateAnd404ForMissingGate() throws Exception {
        var foreign = token(TeamRole.PRODUCT_OWNER, createTeam("foreign").getId());
        assertEquals(403, write(foreign, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(403, write(qaToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        gate.setId(UUID.randomUUID());
        assertEquals(404, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
    }

    @Test void closedNonCurrentGateAndCommentsRemainReadableWithoutWorkspace() throws Exception {
        gate.setStatus(GateStatus.APPROVED); gate.setClosedAt(Instant.now());
        gate.setPayloadJson("{\"human_approval_contract\":\"role_review_v1\",\"comment\":\"approved\",\"decision_actor_type\":\"HUMAN\",\"decision_actor_id\":\"po\"}");
        gateInstanceRepository.save(gate);
        run.setStatus(RunStatus.COMPLETED); run.setCurrentNodeId("done"); run.setWorkspaceRoot(null);
        run.setClearedAt(Instant.now()); runRepository.save(run);
        var comment = comments.save(GateReviewCommentEntity.builder().id(UUID.randomUUID()).gateId(gate.getId())
                .authorUserId(po.getId()).authorUsername(po.getUsername()).authorRole("PRODUCT_OWNER")
                .repositoryAlias("main").filePath("gone.java").diffSide("HEAD")
                .baseSha("a".repeat(40)).headSha("b".repeat(40)).startLine(1).startColumn(1).endLine(1).endColumn(2)
                .selectedText("x").body("history").createdAt(Instant.now()).clientRequestId(UUID.randomUUID()).build());
        var state = read(qaToken, "review"); assertEquals(200, state.getResponse().getStatus());
        assertEquals("APPROVE", data(state).path("final_decision").path("verdict").asText());
        assertEquals(1, data(state).path("comment_summary").path("count").asInt());
        assertFalse(data(state).path("permissions").path("can_comment").asBoolean());
        var history = read(qaToken, "review-comments"); assertEquals(200, history.getResponse().getStatus());
        assertEquals(comment.getId().toString(), data(history).get(0).path("id").asText());
        assertTrue(data(history).get(0).path("review_cycle_id").isNull());
        assertEquals(1, data(history).get(0).path("range").path("start_line").asInt());
        assertEquals("CODE", data(history).get(0).path("context_type").asText());
        assertFalse(data(history).get(0).has("start_line"));
        assertFalse(data(history).get(0).has("end_column"));
    }

    @Test void directApprovalRequiresUuidHeaderRetainsBodyAndDispatchesOnceAcrossReplay() throws Exception {
        prepareGit();
        var body = new LinkedHashMap<String,Object>(Map.of("expected_gate_version", gate.getResourceVersion(), "comment", "approved"));
        assertEquals(400, write(poToken, "approve", body, null).getResponse().getStatus());
        assertEquals(400, write(poToken, "approve", body, "1-1-1-1-1").getResponse().getStatus());
        var key = UUID.randomUUID().toString();
        var first = write(poToken, "approve", body, key); assertEquals(202, first.getResponse().getStatus());
        assertAccepted(first, "awaiting_assignee_decision", "on_approve");
        applyOwnerDecision(GateStatus.APPROVED);
        assertEquals("on_approve", data(first).path("transition").asText());
        assertEquals(data(first), data(write(poToken, "approve", body, key)));
        body.put("comment", "different");
        assertEquals(409, write(poToken, "approve", body, key).getResponse().getStatus());
        verify(wakeup, times(1)).wakeAfterCommit(run.getId());
    }

    @Test void unanimousFinalVerdictReturnsOriginalAcknowledgmentAndCurrentGetShowsClosure() throws Exception {
        prepareGit();
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(200, write(qaToken, "review-decision", decisionBody(0, "QA", "APPROVE", UUID.randomUUID()), null).getResponse().getStatus());
        verify(wakeup, never()).wakeAfterCommit(any());
        var key = UUID.randomUUID();
        var body = decisionBody(cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion(), "SA", "APPROVE", key);
        var sa = token(TeamRole.SA, teamId);
        var ack = write(sa, "review-decision", body, key.toString()); assertEquals(202, ack.getResponse().getStatus());
        assertAccepted(ack, "review_in_progress", "on_approve");
        var acknowledged = data(read(qaToken, "review"));
        assertEquals("REVIEW_IN_PROGRESS", acknowledged.path("phase").asText());
        assertEquals("COMPLETED_UNANIMOUS", acknowledged.path("cycle").path("status").asText());
        applyOwnerDecision(GateStatus.APPROVED);
        assertEquals("APPROVED", data(read(qaToken, "review")).path("phase").asText());
        assertEquals(data(ack), data(write(sa, "review-decision", body, null)));
        verify(wakeup, times(1)).wakeAfterCommit(run.getId());
    }

    @Test void generalRootsReloadReplyAndReplayAfterClosureWithoutCodeContext() throws Exception {
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        var body = new LinkedHashMap<String,Object>(Map.of("body", "general feedback", "client_request_id", UUID.randomUUID().toString()));
        var response = write(qaToken, "review-comments", body, null);
        assertEquals(200, response.getResponse().getStatus());
        var root = data(response);
        assertEquals("GENERAL", root.path("context_type").asText());
        for (String field : List.of("repository_alias", "file_path", "diff_side", "base_sha", "head_sha", "range", "selected_text")) {
            assertTrue(root.has(field) && root.path(field).isNull(), field);
        }
        assertEquals("general feedback", root.path("body").asText());
        assertEquals(root, data(write(qaToken, "review-comments", body, null)));
        assertEquals(root, data(read(poToken, "review-comments")).get(0));
        var replyBody = Map.<String,Object>of("body", "general reply", "client_request_id", UUID.randomUUID());
        var replyRoute = "review-comments/" + root.path("id").asText() + "/replies";
        var replyResponse = write(poToken, replyRoute, replyBody, null);
        assertEquals(200, replyResponse.getResponse().getStatus());
        var reply = data(replyResponse);
        assertEquals(reply, data(read(qaToken, "review-comments")).get(0).path("replies").get(0));
        for (var slot : slots.findByCycleId(cycles.findByGateId(gate.getId()).orElseThrow().getId())) {
            assertNull(slot.getReviewerUserId()); assertEquals(0, slot.getResourceVersion());
        }
        assertEquals(0, cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion());
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setStatus(GateStatus.APPROVED); gate.setClosedAt(Instant.now()); gateInstanceRepository.save(gate);
        assertEquals(root, data(write(qaToken, "review-comments", body, null)));
        assertEquals(reply, data(write(poToken, replyRoute, replyBody, null)));
        assertEquals(409, write(qaToken, "review-comments", Map.of("body", "late", "client_request_id", UUID.randomUUID()), null).getResponse().getStatus());
        body.put("body", "changed");
        assertEquals(409, write(qaToken, "review-comments", body, null).getResponse().getStatus());
        assertEquals(1, comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).size());
        assertEquals(1, data(read(qaToken, "review-comments")).get(0).path("replies").size());
    }

    @Test void generalRootsAcceptExplicitNullContextAndRejectEveryPartialContextAndBlankBody() throws Exception {
        var fields = List.of("repository_alias", "file_path", "diff_side", "base_sha", "head_sha", "range", "selected_text");
        var complete = commentBody("a".repeat(40));
        for (String field : fields) {
            var partial = new LinkedHashMap<String,Object>(Map.of("body", "partial", "client_request_id", UUID.randomUUID()));
            partial.put(field, complete.get(field));
            assertEquals(400, write(qaToken, "review-comments/context", partial, null).getResponse().getStatus(), field);
            assertEquals(400, write(qaToken, "review-comments", partial, null).getResponse().getStatus(), field);
            var missing = new LinkedHashMap<>(complete);
            missing.put(field, null); missing.put("client_request_id", UUID.randomUUID());
            assertEquals(400, write(qaToken, "review-comments/context", missing, null).getResponse().getStatus(), field);
            assertEquals(400, write(qaToken, "review-comments", missing, null).getResponse().getStatus(), field);
        }
        assertEquals(409, write(qaToken, "review-comments", complete, null).getResponse().getStatus());
        for (String body : List.of("", "  ", "\n\t")) {
            assertEquals(400, write(qaToken, "review-comments", Map.of("body", body, "client_request_id", UUID.randomUUID()), null).getResponse().getStatus());
        }
        assertTrue(comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).isEmpty());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
        var explicitNull = new LinkedHashMap<String,Object>(Map.of("body", "no code", "client_request_id", UUID.randomUUID()));
        fields.forEach(field -> explicitNull.put(field, null));
        var accepted = write(qaToken, "review-comments", explicitNull, null);
        assertEquals(200, accepted.getResponse().getStatus());
        assertEquals("GENERAL", data(accepted).path("context_type").asText());
    }

    @Test void authorsCanDeleteTheirOwnMessagesOnlyAfterRepliesAreRemoved() throws Exception {
        var sha = prepareGit();
        var root = data(write(qaToken, "review-comments", confirmedComment(qaToken, commentBody(sha)), null));
        String rootId = root.path("id").asText();
        var reply = data(write(poToken, "review-comments/" + rootId + "/replies",
                Map.of("body", "keep this reply", "client_request_id", UUID.randomUUID()), null));
        String replyId = reply.path("id").asText();
        assertEquals(403, deleteMessage(poToken, rootId));
        assertEquals(403, deleteMessage(qaToken, replyId));
        assertEquals(409, deleteMessage(qaToken, rootId));
        var remaining = data(read(poToken, "review-comments")).get(0);
        assertEquals(root.path("body"), remaining.path("body"));
        assertEquals(reply, remaining.path("replies").get(0));
        assertEquals(root.path("range"), remaining.path("range"));
        assertEquals(204, deleteMessage(poToken, replyId));
        assertEquals(204, deleteMessage(qaToken, rootId));
        assertEquals(204, deleteMessage(qaToken, rootId));
        assertTrue(data(read(poToken, "review-comments")).isEmpty());
        var discussion = data(mockMvc.perform(get("/api/runtime/gates/{id}/review-comments", gate.getId())
                .header("Authorization", "Bearer " + poToken).header("X-Include-Discussion-Version", "true")).andReturn());
        assertEquals(Set.of(rootId, replyId), new HashSet<>(objectMapper.convertValue(
                discussion.path("deleted_message_ids"), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {})));
        assertEquals(root.path("body").asText(), comments.findById(UUID.fromString(rootId)).orElseThrow().getBody());
        assertEquals(404, deleteMessage(poToken, UUID.randomUUID().toString()));
        var later = data(write(poToken, "review-comments", Map.of("body", "retained", "client_request_id", UUID.randomUUID()), null));
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setStatus(GateStatus.APPROVED);
        gateInstanceRepository.save(gate);
        assertEquals(409, deleteMessage(poToken, later.path("id").asText()));
        assertEquals(204, deleteMessage(poToken, replyId));
    }

    @Test void repliesAreImmutableFlatIdempotentDiscussionAndCascadeWithRoot() throws Exception {
        var sha = prepareGit();
        assertTrue(data(read(qaToken, "review")).path("permissions").path("can_comment").asBoolean());
        var root = data(write(qaToken, "review-comments", confirmedComment(qaToken, commentBody(sha)), null));
        assertTrue(root.path("replies").isArray());
        String route = "review-comments/" + root.path("id").asText() + "/replies";
        var key = UUID.randomUUID().toString();
        Map<String,Object> body = Map.of("body", "clarification", "client_request_id", key);
        var response = write(poToken, route, body, key);
        assertEquals(200, response.getResponse().getStatus());
        var reply = data(response);
        assertEquals(root.path("id").asText(), reply.path("root_comment_id").asText());
        assertEquals(po.getId().toString(), reply.path("author_user_id").asText());
        assertEquals("PRODUCT_OWNER", reply.path("author_role").asText());
        assertEquals("clarification", reply.path("body").asText());
        assertEquals(reply, data(write(poToken, route, body, null)));
        assertEquals(409, write(poToken, route, Map.of("body", "changed", "client_request_id", key), null).getResponse().getStatus());
        assertEquals(400, write(poToken, route, body, UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(400, write(poToken, route, Map.of("body", "  ", "client_request_id", UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(404, write(poToken, "review-comments/" + UUID.randomUUID() + "/replies", body, null).getResponse().getStatus());
        var otherGate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(gate.getNodeExecutionId()).nodeId("historical").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("PRODUCT_OWNER").status(GateStatus.APPROVED).payloadJson(MARKER).openedAt(Instant.now()).build());
        var foreignRoot = objectMapper.convertValue(comments.findById(UUID.fromString(root.path("id").asText())).orElseThrow(), GateReviewCommentEntity.class);
        foreignRoot.setId(UUID.randomUUID()); foreignRoot.setGateId(otherGate.getId()); foreignRoot.setClientRequestId(UUID.randomUUID());
        comments.save(foreignRoot);
        assertEquals(404, write(poToken, "review-comments/" + foreignRoot.getId() + "/replies", body, null).getResponse().getStatus());
        assertEquals(403, write(token(TeamRole.TEAM_MEMBER, teamId), route, Map.of("body", "denied", "client_request_id", UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(403, write(token(TeamRole.QA, createTeam("reply-foreign").getId()), route, body, null).getResponse().getStatus());
        assertEquals(reply, data(read(qaToken, "review-comments")).get(0).path("replies").get(0));
        gate.setStatus(GateStatus.APPROVED); gate = gateInstanceRepository.save(gate);
        assertEquals(reply, data(write(poToken, route, body, null)));
        assertEquals(409, write(poToken, route, Map.of("body", "late", "client_request_id", UUID.randomUUID()), null).getResponse().getStatus());
        jdbcTemplate.update("delete from gate_review_comments where id = ?", UUID.fromString(root.path("id").asText()));
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from gate_review_replies", Integer.class));
    }

    @Test void commentsPersistContextReplayWithoutClaimingSlotOrDispatch() throws Exception {
        var sha = prepareGit();
        var body = confirmedComment(poToken, commentBody(sha));
        var first = write(poToken, "review-comments", body, null); assertEquals(200, first.getResponse().getStatus());
        assertTrue(data(first).path("review_cycle_id").isNull());
        assertEquals(po.getId().toString(), data(first).path("author_user_id").asText());
        assertEquals(data(first), data(write(poToken, "review-comments", body, null)));
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        var reviewer = commentBody(sha); reviewer.put("reviewer_role", "QA"); reviewer.put("expected_slot_version", 0);
        confirmedComment(qaToken, reviewer);
        assertEquals(200, write(qaToken, "review-comments", reviewer, null).getResponse().getStatus());
        assertEquals(0, data(read(qaToken, "review")).path("permissions").path("reviewer_slot_version").asLong());
        assertEquals(2, data(read(qaToken, "review-comments")).size());
        assertEquals(2, data(read(qaToken, "review")).path("comment_summary").path("count").asInt());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void qaCanViewPoDiffButCannotWriteAskOrTakeoverFromViewPermission() throws Exception {
        prepareGit();
        var diff = mockMvc.perform(get("/api/gates/{id}/diff", gate.getId()).param("path", "main/README.md")
                .header("Authorization", "Bearer " + qaToken)).andReturn();
        assertEquals(200, diff.getResponse().getStatus());
        assertEquals("reviewed change\n", data(diff).path("modified_content").asText());
        var write = mockMvc.perform(put("/api/runs/{id}/file", run.getId()).param("path", "main/README.md")
                .header("Authorization", "Bearer " + qaToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"unauthorized\",\"base_hash\":\"irrelevant\"}")).andReturn();
        assertEquals(403, write.getResponse().getStatus());
        var ask = mockMvc.perform(post("/api/gates/{id}/ask", gate.getId()).header("Authorization", "Bearer " + qaToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"mutate code\"}")).andReturn();
        assertEquals(403, ask.getResponse().getStatus());
        var takeover = mockMvc.perform(post("/api/gates/{id}/takeover/start", gate.getId()).header("Authorization", "Bearer " + qaToken)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.getResourceVersion(), "takeover_mode", "local")))).andReturn();
        assertEquals(403, takeover.getResponse().getStatus());
        assertEquals("reviewed change\n", java.nio.file.Files.readString(Path.of(run.getWorkspaceRoot()).resolve("main/README.md")));
    }

    @Test void developerCanReadAssignedApprovalChangesAndDiffFromTypeOnlySnapshot() throws Exception {
        useTypeOnlyDeveloperApproval();
        prepareGit();
        var developer = token(TeamRole.DEV, teamId);

        assertGateCodeReadable(developer);
        assertTrue(data(read(developer, "review")).path("permissions").path("can_approve").asBoolean());
    }

    @Test void qaCanReadTypeOnlyDeveloperApprovalButCannotMakeAssigneeDecision() throws Exception {
        useTypeOnlyDeveloperApproval();
        prepareGit();

        assertGateCodeReadable(qaToken);
        assertFalse(data(read(qaToken, "review")).path("permissions").path("can_approve").asBoolean());
        assertEquals(403, write(qaToken, "approve", Map.of("expected_gate_version", gate.getResourceVersion()),
                UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION,
                gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    @Test void anotherTeamCannotReadTypeOnlyApprovalChangesOrDiff() throws Exception {
        useTypeOnlyDeveloperApproval();
        prepareGit();
        var foreign = token(TeamRole.DEV, createTeam("foreign-code-reader").getId());

        for (String endpoint : List.of("changes", "diff")) {
            var result = readGateCode(foreign, endpoint);
            assertEquals(404, result.getResponse().getStatus());
            assertTrue(data(result).isNull() || data(result).isMissingNode());
        }
    }

    @Test void disabledAccountCannotReadTypeOnlyApprovalChangesOrDiff() throws Exception {
        useTypeOnlyDeveloperApproval();
        prepareGit();
        var disabled = createTeamUser("disabled-reader" + UUID.randomUUID(), "test", TeamRole.TEAM_MEMBER, teamId);
        var session = login(disabled.getUsername(), "test");
        disabled.setEnabled(false);
        userRepository.save(disabled);

        for (String endpoint : List.of("changes", "diff")) {
            var result = readGateCode(session, endpoint);
            assertEquals(401, result.getResponse().getStatus());
            assertTrue(data(result).isNull() || data(result).isMissingNode());
        }
    }

    @Test void staleVersionsConflictAndDisagreementDispatchesOnlyFinalAssigneeDecision() throws Exception {
        prepareGit();
        var stale = startBody(UUID.randomUUID()); stale.put("expected_gate_version", 100);
        assertEquals(409, write(poToken, "start-review", stale, null).getResponse().getStatus());
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(409, write(poToken, "approve", Map.of("expected_gate_version", 1), UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(409, write(qaToken, "review-decision", decisionBody(100, "QA", "REWORK", UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(200, write(qaToken, "review-decision", decisionBody(0, "QA", "REWORK", UUID.randomUUID()), null).getResponse().getStatus());
        var sa = token(TeamRole.SA, teamId);
        var ack = write(sa, "review-decision", decisionBody(cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion(), "SA", "APPROVE", UUID.randomUUID()), null);
        assertEquals(200, ack.getResponse().getStatus());
        assertEquals("AWAITING_FINAL_ASSIGNEE_DECISION", data(ack).path("phase").asText());
        verify(wakeup, never()).wakeAfterCommit(any());
        var selected = data(read(poToken, "review"));
        assertTrue(selected.path("permissions").path("can_approve").asBoolean());
        assertFalse(selected.path("permissions").path("can_start_review").asBoolean());
        var key = UUID.randomUUID().toString();
        var body = Map.<String,Object>of("expected_gate_version", selected.path("gate_version").asLong(), "comment", "final");
        assertEquals(202, write(poToken, "approve", body, key).getResponse().getStatus());
        applyOwnerDecision(GateStatus.APPROVED);
        assertEquals(202, write(poToken, "approve", body, key).getResponse().getStatus());
        verify(wakeup, times(1)).wakeAfterCommit(run.getId());
    }

    @Test void directReworkAndInitialReworkUseExistingPoliciesAndSnakeCasePayload() throws Exception {
        prepareGit();
        var initial = startBody(UUID.randomUUID()); initial.put("initial_verdict", "REWORK");
        initial.put("rework", Map.of("instruction", "fix", "keep_changes", true, "session_policy", "new_session"));
        var result = write(poToken, "start-review", initial, null); assertEquals(200, result.getResponse().getStatus());
        assertEquals("fix", data(result).path("initial_decision_payload").path("instruction").asText());
        assertTrue(data(result).path("initial_decision_payload").path("keep_changes").asBoolean());
        assertEquals("new_session", data(result).path("cycle").path("initial_decision_payload").path("session_policy").asText());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void directReworkRequiresKeyAndReplaysWithoutSecondRevisitOrDispatch() throws Exception {
        var sha = prepareGit();
        var body = new LinkedHashMap<String,Object>(Map.of("expected_gate_version", gate.getResourceVersion(), "comment", "rework",
                "instruction", "fix", "keep_changes", true, "session_policy", "new_session"));
        assertEquals(400, write(poToken, "request-rework", body, null).getResponse().getStatus());
        var key = UUID.randomUUID().toString();
        var result = write(poToken, "request-rework", body, key); assertEquals(202, result.getResponse().getStatus());
        assertAccepted(result, "awaiting_assignee_decision", "on_rework");
        applyOwnerDecision(GateStatus.REWORK_REQUESTED);
        assertEquals("on_rework", data(result).path("transition").asText());
        assertEquals(data(result), data(write(poToken, "request-rework", body, key)));
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from audit_events where run_id=? and event_type='gate_rework_requested'", Integer.class, run.getId()));
        verify(wakeup, times(1)).wakeAfterCommit(run.getId());
    }

    @Test void ownedReviewerSlotContinuesByUuidAfterRoleAndLoginChange() throws Exception {
        var sha = prepareGit();
        assertEquals(1, inbox(poToken).size());
        assertEquals(0, inbox(qaToken).size());
        assertEquals(200, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(1, inbox(qaToken).size());
        assertEquals(0, inbox(poToken).size());
        assertEquals(0, inbox(token(TeamRole.TEAM_MEMBER, teamId)).size());
        assertEquals(0, inbox(token(TeamRole.QA, createTeam("other-inbox-team").getId())).size());
        var body = commentBody(sha); body.put("reviewer_role", "QA"); body.put("expected_slot_version", 0);
        confirmedComment(qaToken, body);
        var accepted = write(qaToken, "review-comments", body, null); assertEquals(200, accepted.getResponse().getStatus());
        var historical = slots.findByCycleId(cycles.findByGateId(gate.getId()).orElseThrow().getId()).stream()
                .filter(slot -> slot.getReviewerRole() == TeamRole.QA).findFirst().orElseThrow();
        historical.setReviewerUserId(UUID.fromString(data(accepted).path("author_user_id").asText()));
        historical.setReviewerUsername(userRepository.findById(historical.getReviewerUserId()).orElseThrow().getUsername());
        historical.setStatus(GateReviewSlotStatus.IN_PROGRESS);
        historical.setClaimedAt(Instant.now()); slots.save(historical);
        assertEquals(0, inbox(token(TeamRole.QA, teamId)).size());
        var owner = userRepository.findById(UUID.fromString(data(accepted).path("author_user_id").asText())).orElseThrow();
        var originalName = owner.getUsername();
        owner.setTeamRole(TeamRole.DEV); owner.setUsername("renamed" + UUID.randomUUID()); userRepository.save(owner);
        var changedToken = login(owner.getUsername(), "test");
        assertEquals(1, inbox(changedToken).size());
        var permissions = data(read(changedToken, "review")).path("permissions");
        assertTrue(permissions.path("can_review_decide").asBoolean());
        assertTrue(permissions.path("can_comment").asBoolean());
        assertEquals("QA", permissions.path("reviewer_role").asText());
        assertEquals(200, write(changedToken, "review-decision", decisionBody(0, "QA", "REWORK", UUID.randomUUID()), null).getResponse().getStatus());
        var slot = slots.findByCycleId(cycles.findByGateId(gate.getId()).orElseThrow().getId()).get(0);
        assertEquals(owner.getId(), slot.getReviewerUserId()); assertEquals(originalName, slot.getReviewerUsername());
        assertFalse(data(read(changedToken, "review")).path("permissions").path("can_review_decide").asBoolean());
        assertEquals(0, inbox(changedToken).size());
    }

    JsonNode inbox(String token) throws Exception {
        var result = mockMvc.perform(get("/api/gates/inbox")
                .header("Authorization", "Bearer " + token)).andReturn();
        assertEquals(200, result.getResponse().getStatus());
        return data(result);
    }

    @Test void replayChecksCurrentAccessBeforeReturningOriginalActorHistory() throws Exception {
        var body = startBody(UUID.randomUUID());
        assertEquals(200, write(poToken, "start-review", body, null).getResponse().getStatus());
        po.setTeamId(createTeam("moved").getId()); userRepository.save(po);
        var movedToken = login(po.getUsername(), "test");
        assertEquals(403, write(movedToken, "start-review", body, null).getResponse().getStatus());
        assertEquals(404, read(movedToken, "review").getResponse().getStatus());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
    }

    @Test void automaticBenchmarkDeniesAllHumanApprovalPermissionsAndWrites() throws Exception {
        var sha = prepareGit();
        benchmark("AUTOMATIC");
        var permissions = data(read(poToken, "review")).path("permissions");
        for (String action : List.of("can_approve", "can_rework", "can_start_review", "can_comment", "can_review_decide", "can_takeover")) {
            assertFalse(permissions.path(action).asBoolean(), action);
        }
        assertEquals(403, write(poToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(403, write(poToken, "review-comments", commentBody(sha), null).getResponse().getStatus());
        assertEquals(403, write(poToken, "approve", Map.of("expected_gate_version", gate.getResourceVersion()), UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(403, write(qaToken, "review-decision", decisionBody(0, "QA", "APPROVE", UUID.randomUUID()), null).getResponse().getStatus());
        assertEquals(403, mockMvc.perform(put("/api/runs/{id}/file", run.getId()).param("path", "main/README.md")
                .header("Authorization", "Bearer " + poToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"denied\",\"base_hash\":\"irrelevant\"}")).andReturn().getResponse().getStatus());
        assertEquals(403, mockMvc.perform(post("/api/gates/{id}/ask", gate.getId())
                .header("Authorization", "Bearer " + poToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"mutate\"}")).andReturn().getResponse().getStatus());
        assertEquals(403, mockMvc.perform(post("/api/gates/{id}/takeover/start", gate.getId())
                .header("Authorization", "Bearer " + poToken).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.getResourceVersion(), "takeover_mode", "local"))))
                .andReturn().getResponse().getStatus());
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
        assertTrue(comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).isEmpty());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void manualBenchmarkKeepsExactRoleAndOwnerPoliciesAndModeChangeAllowsCompletedReplayOnly() throws Exception {
        var sha = prepareGit();
        var suite = benchmark("MANUAL");
        assertTrue(data(read(poToken, "review")).path("permissions").path("can_start_review").asBoolean());
        assertFalse(data(read(qaToken, "review")).path("permissions").path("can_approve").asBoolean());
        assertEquals(403, write(qaToken, "start-review", startBody(UUID.randomUUID()), null).getResponse().getStatus());
        var body = startBody(UUID.randomUUID());
        var started = write(poToken, "start-review", body, null); assertEquals(200, started.getResponse().getStatus());
        var comment = commentBody(sha); comment.put("reviewer_role", "QA"); comment.put("expected_slot_version", 0);
        confirmedComment(qaToken, comment);
        var accepted = write(qaToken, "review-comments", comment, null); assertEquals(200, accepted.getResponse().getStatus());
        var other = token(TeamRole.QA, teamId);
        assertTrue(data(read(other, "review")).path("permissions").path("can_review_decide").asBoolean());
        var decision = decisionBody(0, "QA", "REWORK", UUID.randomUUID());
        var decided = write(qaToken, "review-decision", decision, null); assertEquals(200, decided.getResponse().getStatus());
        var sa = token(TeamRole.SA, teamId);
        assertTrue(data(read(sa, "review")).path("permissions").path("can_review_decide").asBoolean());
        benchmarkMode(suite, "AUTOMATIC");
        assertFalse(data(read(sa, "review")).path("permissions").path("can_review_decide").asBoolean());
        assertEquals(data(accepted), data(write(qaToken, "review-comments", comment, null)));
        assertEquals(data(started), data(write(poToken, "start-review", body, null)));
        assertEquals(data(decided), data(write(qaToken, "review-decision", decision, null)));
        assertEquals(403, write(poToken, "review-comments", commentBody(sha), null).getResponse().getStatus());
        assertEquals(403, write(sa, "review-decision", decisionBody(cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion(), "SA", "APPROVE", UUID.randomUUID()), null).getResponse().getStatus());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    @Test void completedDirectBenchmarkApprovalReplaysAfterModeChangeWithoutDispatch() throws Exception {
        prepareGit(); var suite = benchmark("MANUAL");
        var key = UUID.randomUUID().toString(); var body = Map.<String,Object>of("expected_gate_version", gate.getResourceVersion());
        var accepted = write(poToken, "approve", body, key); assertEquals(202, accepted.getResponse().getStatus());
        applyOwnerDecision(GateStatus.APPROVED);
        benchmarkMode(suite, "AUTOMATIC");
        assertEquals(data(accepted), data(write(poToken, "approve", body, key)));
        assertEquals(403, write(poToken, "approve", body, UUID.randomUUID().toString()).getResponse().getStatus());
        verify(wakeup, times(1)).wakeAfterCommit(run.getId());
    }

    @Test void acceptedDirectBenchmarkApprovalReplaysBeforeOwnerApplyAcrossModeChange() throws Exception {
        prepareGit();
        var suite = benchmark("MANUAL");
        var key = UUID.randomUUID().toString();
        var body = Map.<String, Object>of("expected_gate_version", gate.getResourceVersion());
        var accepted = write(poToken, "approve", body, key);
        assertEquals(202, accepted.getResponse().getStatus());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys where completed_at is null", Integer.class));
        var frozen = gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson();
        benchmarkMode(suite, "AUTOMATIC");
        assertEquals(data(accepted), data(write(poToken, "approve", body, key)));
        assertEquals(403, write(poToken, "approve", body, UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(frozen, gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        verify(commits, never()).commitApproveRepositories(any(), any(), any(), any(), any());
        verify(wakeup, times(1)).wakeAfterCommit(run.getId());
        applyOwnerDecision(GateStatus.APPROVED);
        assertEquals(data(accepted), data(write(poToken, "approve", body, key)));
    }

    @Test void directPermissionsRequireTheSameWaitingExecutionAsFreshDecision() throws Exception {
        prepareGit();
        var execution = executions.findById(gate.getNodeExecutionId()).orElseThrow();
        execution.setStatus(NodeExecutionStatus.FAILED); executions.save(execution);
        var permissions = data(read(poToken, "review")).path("permissions");
        assertFalse(permissions.path("can_approve").asBoolean());
        assertFalse(permissions.path("can_rework").asBoolean());
        assertFalse(permissions.path("can_start_review").asBoolean());
        assertEquals(409, write(poToken, "approve", Map.of("expected_gate_version", gate.getResourceVersion()), UUID.randomUUID().toString()).getResponse().getStatus());
        verify(wakeup, never()).wakeAfterCommit(any());
    }

    UUID benchmark(String mode) {
        run.setLaunchSource(RunLaunchSource.BENCHMARK);
        run = runRepository.save(run);
        UUID benchmarkId = UUID.randomUUID();
        UUID definitionId = UUID.randomUUID();
        UUID basketId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                basketId, run.getProjectId(), "flow@1", "[]", "test", Instant.now(), Instant.now());
        jdbcTemplate.update("INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                definitionId, run.getProjectId(), basketId, "{}", "test", Instant.now(), Instant.now());
        jdbcTemplate.update("INSERT INTO benchmark_runs(id,benchmark_id,project_id,reference_flow,challenger_flow,comparison_mode,gate_mode,status,config_json,created_by,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                benchmarkId, definitionId, run.getProjectId(), "flow@1", "flow@2", "SELF_FLOW", mode, "RUNNING", "{}", "test", Instant.now());
        jdbcTemplate.update("INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,candidate_run_id,candidate_run_uuid,source_manifest_json,feature_request,status,availability_status,worker_id) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), benchmarkId, 1, UUID.randomUUID(), run.getId(), run.getId(), "{}", "Review task", "RUNNING", "HEALTHY", worker.identity().workerId());
        return benchmarkId;
    }

    void benchmarkMode(UUID benchmarkId, String mode) {
        jdbcTemplate.update("UPDATE benchmark_runs SET gate_mode=? WHERE id=?", mode, benchmarkId);
    }

    @Test void roleStatusResponsesUseCurrentProfileNamesWithoutRewritingReceipts() throws Exception {
        renameAuthor("Инициатор");
        var start = startBody(UUID.randomUUID());
        var started = data(write(poToken, "start-review", start, null));
        assertEquals("Инициатор", started.path("cycle").path("initiated_by_display_name").asText());
        var decision = decisionBody(0, "QA", "REWORK", UUID.randomUUID());
        var decided = data(write(qaToken, "review-decision", decision, null));
        var qaSlot = decided.path("slots").get(0);
        var qaId = UUID.fromString(qaSlot.path("reviewer_user_id").asText());
        var receipts = jdbcTemplate.queryForList("select response_json from idempotency_keys order by id", String.class);
        assertTrue(receipts.stream().noneMatch(value -> value.contains("DisplayName")));
        renameAuthor("Новое имя инициатора");
        renameUser(qaId, "Новое имя ревьюера");
        var replay = data(write(qaToken, "review-decision", decision, null));
        assertEquals("Новое имя инициатора", replay.path("cycle").path("initiated_by_display_name").asText());
        assertEquals("Новое имя ревьюера", replay.path("slots").get(0).path("reviewer_display_name").asText());
        assertEquals(qaSlot.path("reviewer_username"), replay.path("slots").get(0).path("reviewer_username"));
        assertEquals(qaSlot.path("id"), replay.path("slots").get(0).path("id"));
        assertEquals("REWORK_REQUESTED", replay.path("slots").get(0).path("status").asText());
        assertEquals("Новое имя инициатора", data(write(poToken, "start-review", start, null)).path("cycle").path("initiated_by_display_name").asText());
        assertEquals(receipts, jdbcTemplate.queryForList("select response_json from idempotency_keys order by id", String.class));

        // Earlier V2 votes stored display names alongside the immutable state.
        UUID voteKey = UUID.fromString(decision.get("client_request_id").toString());
        String voteScope = "owned_gate_vote:" + gate.getId() + ":" + qaId;
        var storedVote = receiptRepository.findByIdempotencyKeyAndScope(voteKey.toString(), voteScope).orElseThrow();
        var historical = (ObjectNode) objectMapper.readTree(storedVote.getResponseJson());
        var historicalReview = (ObjectNode) historical.path("review");
        historicalReview.put("initiatedByDisplayName", "Former initiator");
        historicalReview.putObject("reviewerDisplayNames").put(qaSlot.path("id").asText(), "Former reviewer");
        String historicalJson = objectMapper.writeValueAsString(historical);
        storedVote.setResponseJson(historicalJson);
        receiptRepository.saveAndFlush(storedVote);
        assertEquals(replay, data(write(qaToken, "review-decision", decision, null)));
        assertEquals(historicalJson, jdbcTemplate.queryForObject(
                "select response_json from idempotency_keys where idempotency_key=? and scope=?",
                String.class, voteKey.toString(), voteScope));
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setStatus(GateStatus.APPROVED); gate.setClosedAt(Instant.now()); gateInstanceRepository.save(gate);
        run.setStatus(RunStatus.COMPLETED); run.setWorkspaceRoot("/missing/closed-role-history"); runRepository.save(run);
        var closed = data(read(poToken, "review"));
        assertEquals("Новое имя инициатора", closed.path("cycle").path("initiated_by_display_name").asText());
        assertEquals("Новое имя ревьюера", closed.path("slots").get(0).path("reviewer_display_name").asText());
        assertTrue(closed.path("slots").get(1).path("reviewer_display_name").isNull());
    }

    @Test void versionedDiscussionTracksRepliesWithoutChangingTheGateVersion() throws Exception {
        long gateVersion = gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion();
        var original = readDiscussion();
        assertTrue(original.path("discussion_version").asText().matches("[0-9a-f]{64}"));
        assertTrue(original.path("comments").isEmpty());
        var root = data(write(poToken, "review-comments",
                Map.of("body", "original review", "client_request_id", UUID.randomUUID().toString()), null));
        var afterRoot = readDiscussion();
        assertNotEquals(original.path("discussion_version"), afterRoot.path("discussion_version"));
        assertEquals(root.path("id"), afterRoot.path("comments").get(0).path("id"));

        var replyPath = "review-comments/" + root.path("id").asText() + "/replies";
        var body = Map.<String, Object>of("body", "additional context", "client_request_id", UUID.randomUUID().toString());
        var reply = data(write(poToken, replyPath, body, null));
        var afterReply = readDiscussion();
        assertNotEquals(afterRoot.path("discussion_version"), afterReply.path("discussion_version"));
        assertEquals(reply.path("id"), afterReply.path("comments").get(0).path("replies").get(0).path("id"));
        assertEquals(gateVersion, gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion());

        data(write(poToken, replyPath, body, null));
        assertEquals(afterReply.path("discussion_version"), readDiscussion().path("discussion_version"));
        renameAuthor("Updated display name");
        var renamed = readDiscussion();
        assertEquals(afterReply.path("discussion_version"), renamed.path("discussion_version"));
        assertEquals("Updated display name", renamed.path("comments").get(0).path("author_display_name").asText());
        assertTrue(data(read(poToken, "review-comments")).isArray());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void reworkRejectsAStaleDiscussionEvenWhenTheGateVersionMatches(boolean startReview) throws Exception {
        var sha = prepareGit();
        var old = readDiscussion().path("discussion_version").asText();
        var message = Map.<String, Object>of("body", "A later remark", "client_request_id", UUID.randomUUID().toString());
        assertEquals(200, write(poToken, "review-comments", message, null).getResponse().getStatus());

        var parameters = new LinkedHashMap<String, Object>(Map.of("instruction", "fix", "keep_changes", true,
                "session_policy", "new_session", "expected_discussion_version", old));
        UUID key = UUID.randomUUID();
        var body = startReview ? startBody(key) : parameters;
        if (startReview) {
            body.put("initial_verdict", "REWORK");
            body.put("rework", parameters);
        } else {
            body.put("expected_gate_version", gate.getResourceVersion());
        }
        String endpoint = startReview ? "start-review" : "request-rework";
        assertEquals(409, write(poToken, endpoint, body, key.toString()).getResponse().getStatus());
        var unchanged = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        assertEquals(gate.getResourceVersion(), unchanged.getResourceVersion());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, unchanged.getStatus());

        parameters.put("expected_discussion_version", readDiscussion().path("discussion_version").asText());
        assertEquals(startReview ? 200 : 202, write(poToken, endpoint, body, key.toString()).getResponse().getStatus());
        if (!startReview) applyOwnerDecision(GateStatus.REWORK_REQUESTED);
    }

    @Test void reworkBuildsItsInstructionFromConfirmedStoredMessages() throws Exception {
        var sha = prepareGit();
        var rootRequest = commentBody(sha);
        rootRequest.put("body", "unselected root body");
        confirmedComment(poToken, rootRequest);
        var root = data(write(poToken, "review-comments", rootRequest, null));
        var replyPath = "review-comments/" + root.path("id").asText() + "/replies";
        var selectedReply = data(write(poToken, replyPath,
                Map.of("body", "confirmed reply body", "client_request_id", UUID.randomUUID().toString()), null));
        assertEquals(200, write(poToken, replyPath,
                Map.of("body", "unselected reply body", "client_request_id", UUID.randomUUID().toString()), null)
                .getResponse().getStatus());
        var body = new LinkedHashMap<String, Object>(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "expected_discussion_version", readDiscussion().path("discussion_version").asText(),
                "instruction", "unconfirmed client preview", "manual_instruction", "author instruction",
                "keep_changes", true, "session_policy", "new_session",
                "selected_message_ids", List.of(UUID.randomUUID().toString())));
        var key = UUID.randomUUID().toString();
        assertEquals(409, write(poToken, "request-rework", body, key).getResponse().getStatus());

        body.put("selected_message_ids", List.of(selectedReply.path("id").asText()));
        assertEquals(202, write(poToken, "request-rework", body, key).getResponse().getStatus());
        applyOwnerDecision(GateStatus.REWORK_REQUESTED);
        var payload = objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        String instruction = payload.path("instruction").asText();
        assertTrue(instruction.contains("author instruction"));
        assertTrue(instruction.contains("confirmed reply body"));
        assertTrue(instruction.contains("README.md"));
        assertFalse(instruction.contains("unselected root body"));
        assertFalse(instruction.contains("unselected reply body"));
        assertFalse(instruction.contains("unconfirmed client preview"));
    }

    private JsonNode readDiscussion() throws Exception {
        var response = mockMvc.perform(get("/api/runtime/gates/{gateId}/review-comments", gate.getId())
                .header("X-Include-Discussion-Version", "true").header("Authorization", "Bearer " + poToken)).andReturn();
        assertEquals(200, response.getResponse().getStatus());
        return data(response);
    }

    @Test void discussionResponsesUseCurrentProfileNameAfterAdminRenameWithExistingSession() throws Exception {
        var sha = prepareGit();
        renameAuthor("Иван Петров");
        var code = data(write(poToken, "review-comments", confirmedComment(poToken, commentBody(sha)), null));
        var generalBody = new LinkedHashMap<String,Object>(Map.of("body", "general", "client_request_id", UUID.randomUUID().toString()));
        var general = data(write(poToken, "review-comments", generalBody, null));
        var reply = data(write(poToken, "review-comments/" + code.path("id").asText() + "/replies",
                Map.of("body", "answer", "client_request_id", UUID.randomUUID().toString()), null));
        for (var message : List.of(code, general, reply)) {
            assertEquals("Иван Петров", message.path("author_display_name").asText());
            assertEquals(po.getUsername(), message.path("author_username").asText());
            assertEquals(po.getId().toString(), message.path("author_user_id").asText());
            assertEquals("PRODUCT_OWNER", message.path("author_role").asText());
        }
        renameAuthor("Новое имя");
        var history = data(read(qaToken, "review-comments"));
        assertEquals(2, history.size());
        for (var root : history) {
            assertEquals("Новое имя", root.path("author_display_name").asText());
            for (var answer : root.path("replies")) assertEquals("Новое имя", answer.path("author_display_name").asText());
        }
        assertEquals("reviewed", history.get(0).path("selected_text").asText());
    }

    @Test void receiptsReplayWithFreshNamesWithoutRewritingStoredMessagesOrBypassingAccess() throws Exception {
        var service = commentService;
        var rootKey = UUID.randomUUID(); var replyKey = UUID.randomUUID();
        var root = service.create(gate.getId(), new ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand(
                null, null, null, null, null, null, null, null, null, "legacy root", rootKey), po);
        var reply = service.reply(gate.getId(), root.getId(), new ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand("legacy reply", replyKey), po);
        var receipts = jdbcTemplate.queryForList("select response_json from idempotency_keys order by id", String.class);
        assertTrue(receipts.stream().noneMatch(row -> row.toString().contains("authorDisplayName")));
        var storedRoot = objectMapper.valueToTree(comments.findById(root.getId()).orElseThrow());
        renameAuthor("Текущее имя");
        gate.setStatus(GateStatus.APPROVED); gate.setClosedAt(Instant.now()); gateInstanceRepository.save(gate);
        run.setWorkspaceRoot(Path.of(run.getWorkspaceRoot()).resolve("missing-workspace").toString()); run.setStatus(RunStatus.COMPLETED); runRepository.save(run);
        var rootBody = Map.<String,Object>of("body", "legacy root", "client_request_id", rootKey.toString());
        var replyBody = Map.<String,Object>of("body", "legacy reply", "client_request_id", replyKey.toString());
        var rootResponse = data(write(poToken, "review-comments", rootBody, null));
        var replyPath = "review-comments/" + root.getId() + "/replies";
        var replyResponse = data(write(poToken, replyPath, replyBody, null));
        assertEquals(root.getId().toString(), rootResponse.path("id").asText());
        assertEquals(reply.getId().toString(), replyResponse.path("id").asText());
        assertEquals("Текущее имя", rootResponse.path("author_display_name").asText());
        assertEquals("Текущее имя", replyResponse.path("author_display_name").asText());
        var history = data(read(qaToken, "review-comments"));
        assertEquals(1, history.size()); assertEquals(1, history.get(0).path("replies").size());
        assertEquals("Текущее имя", history.get(0).path("author_display_name").asText());
        assertEquals(receipts, jdbcTemplate.queryForList("select response_json from idempotency_keys order by id", String.class));
        assertEquals(storedRoot, objectMapper.valueToTree(comments.findById(root.getId()).orElseThrow()));
        var author = userRepository.findById(po.getId()).orElseThrow();
        author.setTeamId(createTeam("other-authors").getId()); userRepository.save(author);
        assertEquals(403, write(poToken, "review-comments", rootBody, null).getResponse().getStatus());
        assertEquals(403, write(poToken, replyPath, replyBody, null).getResponse().getStatus());
        assertEquals(404, read(poToken, "review-comments").getResponse().getStatus());
    }

    void renameAuthor(String name) throws Exception {
        renameUser(po.getId(), name);
    }

    void renameUser(UUID id, String name) throws Exception {
        var response = mockMvc.perform(patch("/api/admin/users/{id}", id)
                .header("Authorization", "Bearer " + loginAsAdmin()).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("display_name", name)))).andReturn();
        assertEquals(200, response.getResponse().getStatus());
    }

    Map<String,Object> commentBody(String sha) {
        return new LinkedHashMap<>(Map.of("repository_alias", "main", "file_path", "README.md", "diff_side", "HEAD",
                "base_sha", sha, "head_sha", sha, "range", Map.of("start_line", 1, "start_column", 1, "end_line", 1, "end_column", 9),
                "selected_text", "reviewed", "body", "context", "client_request_id", UUID.randomUUID().toString()));
    }
    void useTypeOnlyDeveloperApproval() throws Exception {
        var snapshot = objectMapper.readTree(run.getFlowSnapshotJson());
        var approval = (com.fasterxml.jackson.databind.node.ObjectNode) snapshot.path("nodes").get(0);
        approval.remove("node_kind");
        approval.put("type", "human_approval");
        approval.put("assignee", "DEV");
        run.setFlowSnapshotJson(objectMapper.writeValueAsString(snapshot));
        run = runRepository.save(run);
        gate.setAssigneeRole("DEV");
        gate = gateInstanceRepository.save(gate);
    }

    void assertGateCodeReadable(String actorToken) throws Exception {
        var changes = readGateCode(actorToken, "changes");
        assertEquals(200, changes.getResponse().getStatus());
        assertEquals(gate.getId().toString(), data(changes).path("gate_id").asText());
        assertEquals(1, data(changes).path("git_changes").size());
        assertEquals("main/README.md", data(changes).path("git_changes").get(0).path("workspace_path").asText());
        var diff = readGateCode(actorToken, "diff");
        assertEquals(200, diff.getResponse().getStatus());
        assertEquals("baseline\n", data(diff).path("original_content").asText());
        assertEquals("reviewed change\n", data(diff).path("modified_content").asText());
    }

    MvcResult readGateCode(String actorToken, String endpoint) throws Exception {
        var request = get("/api/gates/{id}/" + endpoint, gate.getId())
                .header("Authorization", "Bearer " + actorToken);
        if ("diff".equals(endpoint)) request.param("path", "main/README.md");
        return mockMvc.perform(request).andReturn();
    }

    String prepareGit() throws Exception {
        var root = java.nio.file.Files.createDirectories(Path.of(run.getWorkspaceRoot()).resolve("main"));
        git(root, "init", "-b", "main"); git(root, "config", "user.name", "Review Test"); git(root, "config", "user.email", "review@example.com");
        java.nio.file.Files.writeString(root.resolve("README.md"), "baseline\n");
        git(root, "add", "README.md"); git(root, "commit", "-m", "baseline");
        var sha = git(root, "rev-parse", "HEAD").trim();
        repositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId()).alias("main")
                .repoUrl("file:///unused").targetBranch("main").workBranch("main").baseHeadSha(sha)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        var work = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeId("work")
                .nodeKind("command").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).currentLine(true)
                .startedAt(Instant.now().minusSeconds(60)).finishedAt(Instant.now().minusSeconds(50)).build());
        checkpoints.takePreAttemptCheckpoint(run, work);
        audit.appendAudit(run.getId(), work.getId(), null, "node_execution_started", ActorType.SYSTEM,
                "runtime", Map.of("node_id", work.getNodeId(), "node_kind", work.getNodeKind(), "attempt_no", work.getAttemptNo()));
        var gateAttempt = executions.findById(gate.getNodeExecutionId()).orElseThrow();
        audit.appendAudit(run.getId(), gateAttempt.getId(), null, "node_execution_started", ActorType.SYSTEM,
                "runtime", Map.of("node_id", gateAttempt.getNodeId(), "node_kind", gateAttempt.getNodeKind(),
                        "attempt_no", gateAttempt.getAttemptNo()));
        java.nio.file.Files.writeString(root.resolve("README.md"), "reviewed change\n");
        var heads = Map.of("main", sha);
        var payload = (ObjectNode) objectMapper.readTree(gate.getPayloadJson());
        payload.set("review_base_head_shas", objectMapper.valueToTree(heads));
        payload.set("review_tree_shas", objectMapper.valueToTree(commits.captureReviewTreeShas(run, heads)));
        gate.setPayloadJson(objectMapper.writeValueAsString(payload));
        gate = gateInstanceRepository.save(gate);
        return sha;
    }
    String git(java.nio.file.Path root, String... args) throws Exception {
        var command = new ArrayList<String>(List.of("git")); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        var output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output); return output;
    }

    private Map<String, Object> confirmedComment(String token, Map<String, Object> body) throws Exception {
        var confirmation = write(token, "review-comments/context", body, null);
        assertEquals(200, confirmation.getResponse().getStatus(), confirmation.getResponse().getContentAsString());
        String signature = data(confirmation).path("context_signature").asText();
        assertFalse(signature.isBlank());
        body.put("context_signature", signature);
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        return body;
    }

    private void assertAccepted(MvcResult receipt, String status, String transition) throws Exception {
        var body = data(receipt);
        assertEquals(gate.getId().toString(), body.path("gate_id").asText());
        assertEquals(run.getId().toString(), body.path("run_id").asText());
        assertDoesNotThrow(() -> UUID.fromString(body.path("command_id").asText()));
        assertEquals(status, body.path("status").asText());
        assertEquals("queued", body.path("next_run_status").asText());
        assertEquals(transition, body.path("transition").asText());
    }

    private void applyOwnerDecision(GateStatus expected) {
        var current = queue.findOwnedRun(worker.identity(), run.getId()).orElseThrow();
        assertEquals(RunStatus.QUEUED, current.status());
        assertEquals(Optional.of(true), ownerApproval.applyIfPending(current.fence()));
        assertEquals(expected, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    Map<String, Object> startBody(UUID key) {
        var body = new LinkedHashMap<String,Object>(); body.put("expected_gate_version", gate.getResourceVersion());
        body.put("initial_verdict", "APPROVE"); body.put("comment", "initial"); body.put("rework", null);
        body.put("client_request_id", key.toString()); return body;
    }
    Map<String,Object> decisionBody(long version, String role, String verdict, UUID key) {
        return new LinkedHashMap<>(Map.of("expected_cycle_version", version, "reviewer_role", role,
                "verdict", verdict, "comment", "decision", "client_request_id", key.toString()));
    }
    String token(TeamRole role, UUID team) throws Exception {
        var actor = createTeamUser(role.name() + UUID.randomUUID(), "test", role, team); return login(actor.getUsername(), "test");
    }
    MvcResult read(String token, String path) throws Exception {
        return mockMvc.perform(get("/api/runtime/gates/{id}/" + path, gate.getId()).header("Authorization", "Bearer " + token)).andReturn();
    }
    MvcResult write(String token, String path, Map<String,Object> body, String key) throws Exception {
        var request = post("/api/runtime/gates/{id}/" + path, gate.getId()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mockMvc.perform(request).andReturn();
    }
    int deleteMessage(String token, String messageId) throws Exception {
        return mockMvc.perform(delete("/api/runtime/gates/{id}/review-comments/{messageId}", gate.getId(), messageId)
                .header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus();
    }
    JsonNode data(MvcResult result) throws Exception { return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data"); }
}
