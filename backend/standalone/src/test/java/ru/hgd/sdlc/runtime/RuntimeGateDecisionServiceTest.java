package ru.hgd.sdlc.runtime;

import static ru.hgd.sdlc.runtime.support.NotificationTestDeliveries.*;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeGateDecisionServiceTest extends RuntimeIntegrationTestBase {
    @MockBean
    private HookDispatchService hookDispatchService;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder submissionSummaryBuilder;

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.RunStateTxService submissionRunState;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.support.GateSubmissionValidator submissionValidator;

    private GateDecisionService gateDecisionService;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private String token;
    private Project project;
    private User flowConfigurator;
    private User techApprover;

    @org.springframework.beans.factory.annotation.Autowired
    void setGateDecisionService(GateDecisionService gateDecisionService) {
        this.gateDecisionService = gateDecisionService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setNodeExecutionRepository(ExecutionNodeExecutionRepository nodeExecutionRepository) {
        this.nodeExecutionRepository = nodeExecutionRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository reviewCycles;
    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository reviewSlots;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository reviewComments;

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.service.GateReviewCommentService discussions;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService inputRevisitWorkspace;


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"direct", "automatic", "final"})
    void reworkBuildsAllGateCommentsAndUsesOriginalOrExplicitPolicies(String mode) throws Exception {
        var gate = newReviewGate("comment-rework-" + mode,
                mode.equals("final") ? "shared_run_session" : "isolated_attempt_sessions");
        persistInline(gate, null, "Before cycle", 1);
        ru.hgd.sdlc.domain.execution.GateReviewCycleEntity cycle = null;
        if (!mode.equals("direct")) {
            cycle = completeReview(gate, mode.equals("automatic")
                    ? ru.hgd.sdlc.domain.execution.GateReviewVerdict.REWORK
                    : ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE);
            var slot = reviewSlots.findByCycleId(cycle.getId()).getFirst();
            slot.setDecisionComment("Reviewer verdict feedback");
            reviewSlots.save(slot);
            persistInline(gate, cycle.getId(), "During cycle", 2);
        }
        if (mode.equals("automatic")) {
            gateDecisionService.applyReviewOutcome(gate.getId(), cycle.getId());
        } else {
            if (mode.equals("final")) {
                cycle.setStatus(ru.hgd.sdlc.domain.execution.GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
                reviewCycles.save(cycle);
                gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
                gate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
                gate = gateInstanceRepository.save(gate);
            }
            gateDecisionService.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                    "Explicit comment", "Explicit instruction", true,
                    mode.equals("final") ? "resume_previous_session" : "new_session", List.of()), techApprover);
        }
        var payload = objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        String instruction = payload.path("instruction").asText();
        Assertions.assertTrue(instruction.startsWith("Assignee instruction:\n" + (mode.equals("automatic") ? "Keep original instruction" : "Explicit instruction")));
        Assertions.assertTrue(instruction.contains("Discussion context:"));
        Assertions.assertTrue(instruction.contains("Before cycle"));
        if (!mode.equals("direct")) {
            Assertions.assertTrue(instruction.indexOf("Before cycle") < instruction.indexOf("During cycle"));
            Assertions.assertTrue(instruction.contains("Reviewer verdict feedback"));
        }
        Assertions.assertTrue(instruction.contains("main"));
        Assertions.assertTrue(instruction.contains("src/removed.ts"));
        Assertions.assertTrue(instruction.contains("BASE"));
        Assertions.assertTrue(instruction.contains("historical selection"));
        Assertions.assertEquals("keep", payload.path("mode").asText());
        Assertions.assertEquals(mode.equals("final") ? "resume_previous_session" : "new_session",
                payload.path("session_policy_effective").asText());
        Assertions.assertEquals(mode.equals("direct") ? 1 : 2, reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).size());
    }

    @Test
    void approveLeavesCommentsInHistoryWithoutAddingReworkInstruction() throws Exception {
        var gate = newReviewGate("comment-approve");
        persistInline(gate, null, "History only", 1);
        gateDecisionService.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of()), techApprover);
        Assertions.assertEquals(1, reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).size());
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        Assertions.assertFalse(summary.toString().contains("History only"));
        Assertions.assertFalse(summary.has("rework_instruction"));
    }

    private void persistInline(GateInstanceEntity gate, UUID cycleId, String body, int ordinal) {
        reviewComments.save(ru.hgd.sdlc.domain.execution.GateReviewCommentEntity.builder()
                .id(new UUID(0, ordinal)).gateId(gate.getId()).reviewCycleId(cycleId)
                .authorUserId(techApprover.getId()).authorUsername(techApprover.getUsername()).authorRole("TEAM_MEMBER")
                .repositoryAlias("main").filePath("src/removed.ts").diffSide("BASE")
                .baseSha("a".repeat(40)).headSha("b".repeat(40))
                .startLine(2).startColumn(3).endLine(4).endColumn(7).selectedText("historical selection")
                .body(body).createdAt(Instant.now().plusSeconds(ordinal)).clientRequestId(UUID.randomUUID()).build());
    }

    @Test
    void directDecisionHasNoCycleAndNewSnapshotCarriesDefaultAssignment() throws Exception {
        var gate = newReviewGate("direct-contract");
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        Assertions.assertEquals("role_review_v1", objectMapper.readTree(run.getLaunchParamsJson()).path("human_approval_contract").asText());
        Assertions.assertEquals("TEAM_MEMBER", gate.getAssigneeRole());
        Assertions.assertEquals("QA", objectMapper.readTree(gate.getPayloadJson()).path("reviewers").get(0).asText());
        gateDecisionService.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "Direct", List.of()), flowConfigurator);
        Assertions.assertTrue(reviewCycles.findByGateId(gate.getId()).isEmpty());
        Assertions.assertEquals("role_review_v1", objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson()).path("human_approval_contract").asText());
    }

    @Test
    void republishedFlowCannotChangeSnapshotAssigneeOrReviewers() throws Exception {
        var gate = newReviewGate("snapshot-republish");
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        var published = flowVersionRepository.findAllByOrderBySavedAtDesc().stream()
                .filter(flow -> flow.getCanonicalName().equals(run.getFlowCanonicalName())).findFirst().orElseThrow();
        published.setFlowYaml(published.getFlowYaml().replace("reviewers: [QA]", "assignee: DEV\n    reviewers: [SA]"));
        flowVersionRepository.save(published);
        Assertions.assertEquals("TEAM_MEMBER", gate.getAssigneeRole());
        Assertions.assertEquals("QA", objectMapper.readTree(gate.getPayloadJson()).path("reviewers").get(0).asText());
        GateActionResult result = gateDecisionService.approveGate(gate.getId(),
                new ApproveGateCommand(gate.getResourceVersion(), "Snapshot role", List.of()), techApprover);
        Assertions.assertEquals(GateStatus.APPROVED, result.gate().getStatus());
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        Assertions.assertEquals("TEAM_MEMBER", summary.path("assignee_role").asText());
        Assertions.assertEquals("QA", summary.path("reviewers").get(0).asText());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(ru.hgd.sdlc.domain.execution.GateReviewVerdict.class)
    void persistedMatchingOutcomeUsesExistingTransitionWithSystemAudit(ru.hgd.sdlc.domain.execution.GateReviewVerdict verdict) throws Exception {
        var gate = newReviewGate("system-" + verdict.name().toLowerCase());
        var cycle = completeReview(gate, verdict);
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        var currentGate = gate;
        Assertions.assertThrows(ConflictException.class, () -> gateDecisionService.approveGate(currentGate.getId(),
                new ApproveGateCommand(currentGate.getResourceVersion(), "Operator", List.of()), flowConfigurator));
        Assertions.assertThrows(ConflictException.class, () -> gateDecisionService.startTakeover(currentGate.getId(),
                new StartTakeoverCommand(currentGate.getResourceVersion(), "Takeover", "local"), flowConfigurator));
        GateActionResult result = gateDecisionService.applyReviewOutcome(gate.getId(), cycle.getId());
        Assertions.assertEquals(verdict == ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE
                ? GateStatus.APPROVED : GateStatus.REWORK_REQUESTED, result.gate().getStatus());
        String eventName = verdict == ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE ? "gate_approved" : "gate_rework_requested";
        var audit = auditEventRepository.findByRunIdOrderBySequenceNoAsc(gate.getRunId()).stream()
                .filter(event -> eventName.equals(event.getEventType())).findFirst().orElseThrow();
        Assertions.assertEquals(ru.hgd.sdlc.domain.execution.ActorType.SYSTEM, audit.getActorType());
        Assertions.assertEquals("gate-review-system", audit.getActorId());
        var payload = objectMapper.readTree(audit.getPayloadJson());
        Assertions.assertEquals(cycle.getInitiatedByUserId().toString(), payload.path("initial_actor_user_id").asText());
        Assertions.assertEquals("deleted-original-assignee", payload.path("initial_actor_username").asText());
        var replay = gateDecisionService.applyReviewOutcome(currentGate.getId(), cycle.getId());
        Assertions.assertEquals(result.gate().getResourceVersion(), replay.gate().getResourceVersion());
        Assertions.assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(gate.getRunId()).stream()
                .filter(event -> eventName.equals(event.getEventType())).count());
    }

    @Test
    void finalPhaseAllowsDirectDecisionAndRetainsExistingCycle() throws Exception {
        var gate = newReviewGate("final-contract");
        var cycle = completeReview(gate, ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE);
        cycle.setStatus(ru.hgd.sdlc.domain.execution.GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
        reviewCycles.save(cycle);
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
        gate = gateInstanceRepository.save(gate);
        var result = gateDecisionService.approveGate(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "Final", List.of()), flowConfigurator);
        Assertions.assertEquals(GateStatus.APPROVED, result.gate().getStatus());
        Assertions.assertEquals(cycle.getId(), reviewCycles.findByGateId(gate.getId()).orElseThrow().getId());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = GateStatus.class,
            names = {"AWAITING_ASSIGNEE_DECISION", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void assigneeTakeoverServiceRoundTripPreservesOriginAndReviewHistory(GateStatus origin) throws Exception {
        var gate = newReviewGate("takeover-origin-" + origin.name().toLowerCase());
        UUID cycleId = null;
        if (origin == GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION) {
            var cycle = completeReview(gate, ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE);
            cycle.setStatus(ru.hgd.sdlc.domain.execution.GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
            reviewCycles.save(cycle);
            cycleId = cycle.getId();
            gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
            gate.setStatus(origin);
            gate = gateInstanceRepository.save(gate);
        }
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("main").resolve("takeover-session-test.txt"),
                "First session snapshot\n", StandardCharsets.UTF_8);
        var takeover = gateDecisionService.startTakeover(gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over", "local"), techApprover);
        Assertions.assertEquals(origin.name(), objectMapper.readTree(takeover.gate().getPayloadJson())
                .path("takeover").path("origin_approval_phase").asText());
        var firstPayload = objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        Assertions.assertTrue(firstPayload.hasNonNull("takeover_snapshot_commit_sha"));
        Assertions.assertEquals("Take over", firstPayload.path("takeover_comment").asText());
        var returned = gateDecisionService.completeTakeover(gate.getId(), new CompleteTakeoverCommand(
                takeover.gate().getResourceVersion(), "Back to gate", null, true, TakeoverCompletionMode.RETURN_TO_GATE), techApprover);
        Assertions.assertEquals(origin, returned.gate().getStatus());
        if (cycleId != null) {
            Assertions.assertEquals(cycleId, reviewCycles.findByGateId(gate.getId()).orElseThrow().getId());
            Assertions.assertEquals(1, reviewSlots.findByCycleId(cycleId).size());
            Assertions.assertNotEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, returned.gate().getStatus());
        }
        var completedPayload = objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        Assertions.assertTrue(completedPayload.hasNonNull("takeover_completed_at"));
        Assertions.assertEquals("Back to gate", completedPayload.path("takeover_complete_comment").asText());
        var nextTakeover = gateDecisionService.startTakeover(gate.getId(),
                new StartTakeoverCommand(returned.gate().getResourceVersion(), "   ", "local"), techApprover);
        var persistedSecondGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        var secondPayload = objectMapper.readTree(persistedSecondGate.getPayloadJson());
        Assertions.assertNotEquals(firstPayload.path("takeover_session_id").asText(),
                secondPayload.path("takeover_session_id").asText());
        Assertions.assertAll("The new persisted takeover session must replace the completed session",
                List.of("takeover_completed_by", "takeover_completed_at", "takeover_completion_mode",
                        "takeover_completed_repositories", "takeover_remote_head_sha", "takeover_complete_comment",
                        "takeover_snapshot_commit_sha", "takeover_comment", "takeover_repository_base_head_shas")
                        .stream().map(field -> (org.junit.jupiter.api.function.Executable)
                                () -> Assertions.assertFalse(secondPayload.has(field), field)));
        Assertions.assertEquals("role_review_v1", secondPayload.path("human_approval_contract").asText());
        Assertions.assertEquals("TEAM_MEMBER", secondPayload.path("assignee_role").asText());
        Assertions.assertEquals("TEAM_MEMBER", persistedSecondGate.getAssigneeRole());
        Assertions.assertEquals("QA", secondPayload.path("reviewers").get(0).asText());
        Assertions.assertEquals(origin.name(), secondPayload.path("takeover").path("origin_approval_phase").asText());
        Assertions.assertEquals(firstPayload.path("review_base_head_shas"), secondPayload.path("review_base_head_shas"));
        if (cycleId != null) {
            Assertions.assertEquals(cycleId, reviewCycles.findByGateId(gate.getId()).orElseThrow().getId());
            Assertions.assertEquals(1, reviewSlots.findByCycleId(cycleId).size());
        }
        var approved = gateDecisionService.completeTakeover(gate.getId(), new CompleteTakeoverCommand(
                nextTakeover.gate().getResourceVersion(), "Complete", null, true, TakeoverCompletionMode.APPROVE_AND_CONTINUE), techApprover);
        Assertions.assertEquals(GateStatus.APPROVED, approved.gate().getStatus());
        Assertions.assertEquals("role_review_v1", objectMapper.readTree(approved.gate().getPayloadJson()).path("human_approval_contract").asText());
        if (cycleId != null) Assertions.assertEquals(cycleId, reviewCycles.findByGateId(gate.getId()).orElseThrow().getId());
    }

    private GateInstanceEntity newReviewGate(String name) throws Exception {
        return newReviewGate(name, "isolated_attempt_sessions");
    }

    private GateInstanceEntity newReviewGate(String name, String sessionMode) throws Exception {
        var flow = createPublishedFlow(name, humanApprovalFlowYaml(name, "NEW_REVIEW")
                .replace("assignee: TEAM_MEMBER", "reviewers: [QA]"), "implement-change");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review contract", sessionMode);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        return waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
    }

    private ru.hgd.sdlc.domain.execution.GateReviewCycleEntity completeReview(GateInstanceEntity gate,
            ru.hgd.sdlc.domain.execution.GateReviewVerdict verdict) throws Exception {
        var cycle = reviewCycles.save(ru.hgd.sdlc.domain.execution.GateReviewCycleEntity.builder()
                .id(UUID.randomUUID()).gateId(gate.getId()).initialVerdict(verdict)
                .initialDecisionPayloadJson(objectMapper.writeValueAsString(verdict == ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE
                        ? new ApproveGateCommand(gate.getResourceVersion(), "Initial approve", List.of())
                        : new ReworkGateCommand(gate.getResourceVersion(), "Initial rework", "Keep original instruction", true, "new_session", List.of())))
                .initiatedByUserId(UUID.randomUUID()).initiatedByUsername("deleted-original-assignee")
                .status(ru.hgd.sdlc.domain.execution.GateReviewCycleStatus.COMPLETED_UNANIMOUS)
                .startedAt(Instant.now()).completedAt(Instant.now()).build());
        reviewSlots.save(ru.hgd.sdlc.domain.execution.GateReviewSlotEntity.builder().id(UUID.randomUUID())
                .reviewCycleId(cycle.getId()).reviewerRole(ru.hgd.sdlc.domain.auth.TeamRole.QA)
                .reviewerUserId(UUID.randomUUID()).reviewerUsername("qa")
                .status(verdict == ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE
                        ? ru.hgd.sdlc.domain.execution.GateReviewSlotStatus.APPROVED
                        : ru.hgd.sdlc.domain.execution.GateReviewSlotStatus.REWORK_REQUESTED)
                .claimedAt(Instant.now()).decidedAt(Instant.now()).build());
        gate.setStatus(GateStatus.REVIEW_IN_PROGRESS);
        gateInstanceRepository.save(gate);
        return cycle;
    }

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        stubEnqueue(hookDispatchService);
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
        flowConfigurator = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .displayName("Flow Configurator")
                .globalRole(ru.hgd.sdlc.domain.auth.GlobalRole.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
        techApprover = User.builder()
                .id(UUID.randomUUID())
                .username("tech-approver")
                .displayName("Tech Approver")
                .teamRole(ru.hgd.sdlc.domain.auth.TeamRole.TEAM_MEMBER)
                .teamId(project.getTeamId())
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openingGateDispatchesWaitingHookWithCommittedState(boolean input) throws Exception {
        List<String> observed = new CopyOnWriteArrayList<>();
        CountDownLatch hookReceived = new CountDownLatch(1);
        doAnswer(invocation -> {
            UUID runId = invocation.<List<UUID>>getArgument(0).getFirst();
            observed.add(jdbcTemplate.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId));
            observed.add(gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
                    runId, List.of(GateStatus.AWAITING_INPUT, GateStatus.AWAITING_ASSIGNEE_DECISION))
                    .orElseThrow().getStatus().name());
            hookReceived.countDown();
            return null;
        }).when(hookDispatchService).deliver(org.mockito.ArgumentMatchers.argThat(ids -> event(ids) == WebhookEvent.GATE_WAITING));
        String name = "gate-waiting-hook";
        var flow = createPublishedFlow(name,
                input ? humanInputFlowYaml(name) : humanApprovalFlowYaml(name, "WAITING_HOOK"),
                input ? "draft-questions" : "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Wait for human");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        Assertions.assertTrue(hookReceived.await(2, TimeUnit.SECONDS), "Gate waiting webhook was not received");
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_WAITING));
        Assertions.assertEquals(List.of("WAITING_GATE", input ? "AWAITING_INPUT" : "AWAITING_ASSIGNEE_DECISION"), observed);
    }

    @Test
    void submittedInputDispatchesDecisionAfterGateAndTransitionAreSaved() throws Exception {
        var flow = createPublishedFlow("gate-input-hook", humanInputFlowYaml("gate-input-hook"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(gate.getPayloadJson());
        payload.putArray("worker_commands").addObject().put("command_id", "past-input").put("status", "CONFLICT");
        payload.putObject("future_field").put("version", 1);
        gate.setPayloadJson(objectMapper.writeValueAsString(payload));
        gate = gateInstanceRepository.save(gate);
        List<String> observed = observeDecision(runId, gate.getId());

        gateDecisionService.submitInput(gate.getId(), new SubmitInputCommand(gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64("Q1: answered\n"))),
                "Answered"), flowConfigurator);

        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(List.of("QUEUED", "SUBMITTED", "complete"), observed);
        var closed = objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        Assertions.assertEquals(payload.path("worker_commands"), closed.path("worker_commands"));
        Assertions.assertEquals(payload.path("future_field"), closed.path("future_field"));
        Assertions.assertEquals("Answered", closed.path("comment").asText());
    }

    @Test
    void cancelledInputDoesNotPublishDecisionOrOverwriteCancelledGate() throws Exception {
        var flow = createPublishedFlow("input-cancel-race", humanInputFlowYaml("input-cancel-race"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Cancel input");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        doAnswer(invocation -> {
            submissionRunState.cancelRun(runId, "reviewer");
            return invocation.callRealMethod();
        }).when(submissionSummaryBuilder).buildGateSubmitStepSummary(any(), any(), any());

        Assertions.assertThrows(ConflictException.class, () -> gateDecisionService.submitInput(gate.getId(),
                inputCommand(gate, "Cancelled answer"), flowConfigurator));

        Assertions.assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        Assertions.assertEquals(GateStatus.CANCELLED, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
        verify(hookDispatchService, never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void concurrentInputSubmissionsAcceptSameVersionOnlyOnce() throws Exception {
        var flow = createPublishedFlow("input-duplicate-race", humanInputFlowYaml("input-duplicate-race"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Concurrent input");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        CountDownLatch firstPrepared = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondPrepared = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger preparations = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            Object validated = invocation.callRealMethod();
            if (preparations.incrementAndGet() == 1) {
                firstPrepared.countDown();
                Assertions.assertTrue(releaseFirst.await(10, TimeUnit.SECONDS));
            } else {
                secondPrepared.countDown();
            }
            return validated;
        }).when(submissionValidator).applyAndValidateHumanInputSubmission(any(), any(), any(), any());
        var first = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                gateDecisionService.submitInput(gate.getId(), inputCommand(gate, "First answer"), flowConfigurator));
        Assertions.assertTrue(firstPrepared.await(10, TimeUnit.SECONDS));
        var second = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            secondStarted.countDown();
            try {
                gateDecisionService.submitInput(gate.getId(), inputCommand(gate, "Second answer"), flowConfigurator);
                return false;
            } catch (ConflictException expected) {
                return true;
            }
        });
        boolean preparedConcurrently;
        try {
            Assertions.assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
            preparedConcurrently = secondPrepared.await(1, TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
        }
        first.get(10, TimeUnit.SECONDS);
        boolean secondRejected = second.get(10, TimeUnit.SECONDS);
        Assertions.assertFalse(preparedConcurrently, "Input workspace writes must be serialized");
        Assertions.assertTrue(secondRejected, "A stale second submission must conflict");
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> "gate_input_submitted".equals(event.getEventType())).count());
    }

    private SubmitInputCommand inputCommand(GateInstanceEntity gate, String answer) {
        return new SubmitInputCommand(gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64(answer))), answer);
    }

    private List<String> observeDecision(UUID runId, UUID gateId) {
        List<String> observed = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            RunEntity savedRun = runRepository.findById(runId).orElseThrow();
            observed.add(savedRun.getStatus().name());
            observed.add(gateInstanceRepository.findById(gateId).orElseThrow().getStatus().name());
            observed.add(savedRun.getCurrentNodeId());
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        return observed;
    }

    @Test
    void submitInputExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow("gate-submit-version", humanInputFlowYaml("gate-submit-version"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion() + 1,
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        encodeBase64("# Questions\n\nQ1: answer\n")
                )),
                "Answers"
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void approveExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow(
                "gate-approve-version",
                humanApprovalFlowYaml("gate-approve-version", "APPROVE_MISMATCH"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(
                gate.getResourceVersion() + 1,
                "Approve",
                List.of()
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.approveGate(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-version",
                humanApprovalFlowYaml("gate-rework-version", "REWORK_MISMATCH"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion() + 1,
                "Needs update",
                "Adjust naming",
                true,
                "new_session",
                List.of()
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void startTakeoverTransitionsRunAndGateAndPushesWorkBranch() throws Exception {
        var flow = createPublishedFlow(
                "gate-takeover-start",
                humanApprovalFlowYaml("gate-takeover-start", "TAKEOVER_START"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and then take over");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        GateActionResult result = gateDecisionService.startTakeover(
                gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over in IDE", "ide"),
                flowConfigurator
        );

        Assertions.assertEquals(RunStatus.HUMAN_TAKEOVER, result.run().getStatus());
        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, updatedGate.getStatus());

        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals(run.getWorkBranch(), payload.path("takeover_branch").asText());
        Assertions.assertEquals("origin", payload.path("takeover_remote_name").asText());
        Assertions.assertFalse(payload.path("takeover_base_head_sha").asText().isBlank());

        String remoteHead = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "ls-remote", "--heads", "origin", run.getWorkBranch())
                .split("\\s+")[0];
        Assertions.assertEquals(payload.path("takeover_base_head_sha").asText(), remoteHead);
    }

    @Test
    void completeTakeoverRejectsUnchangedRemoteHead() throws Exception {
        var flow = createPublishedFlow(
                "gate-takeover-unchanged-head",
                humanApprovalFlowYaml("gate-takeover-unchanged-head", "TAKEOVER_UNCHANGED"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and then take over");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        gateDecisionService.startTakeover(
                gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over in IDE", "ide"),
                flowConfigurator
        );

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();

        Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.completeTakeover(
                        gate.getId(),
                        new CompleteTakeoverCommand(takeoverGate.getResourceVersion(), "Continue flow", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE),
                        flowConfigurator
                )
        );
    }

    @Test
    void completeTakeoverPreservesRunScopedArtifactsForNextNode() throws Exception {
        var flow = createPublishedFlow(
                "gate-takeover-preserve-run-artifacts",
                takeoverPreserveRunArtifactsFlowYaml("gate-takeover-preserve-run-artifacts"),
                "write-plan"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Preserve run artifacts after takeover");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        Path runArtifactPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("write-plan")
                .resolve("attempt-1")
                .resolve("implementation-plan.md");
        Assertions.assertTrue(Files.exists(runArtifactPath), "Plan artifact should exist before takeover");

        gateDecisionService.startTakeover(
                gate.getId(),
                new StartTakeoverCommand(gate.getResourceVersion(), "Take over locally", "local"),
                flowConfigurator
        );

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gateDecisionService.completeTakeover(
                gate.getId(),
                new CompleteTakeoverCommand(takeoverGate.getResourceVersion(), "Continue flow", null, true, TakeoverCompletionMode.APPROVE_AND_CONTINUE),
                flowConfigurator
        );

        RunEntity continuedRun = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalStateException("Run not found after takeover completion"));
        Assertions.assertEquals(RunStatus.QUEUED, continuedRun.getStatus());
        Assertions.assertEquals("apply-plan", continuedRun.getCurrentNodeId());
        Assertions.assertTrue(Files.exists(runArtifactPath), "Plan artifact should survive takeover completion");
    }

    @Test
    void submitInputRequiredArtifactMustBeModified() throws Exception {
        var flow = createPublishedFlow("gate-required-input", humanInputFlowYaml("gate-required-input"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        Path unchangedPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(gate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String unchangedContent = Files.readString(unchangedPath, StandardCharsets.UTF_8);

        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        encodeBase64(unchangedContent)
                )),
                "No edits"
        );

        Assertions.assertThrows(
                UnprocessableEntityException.class,
                () -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator)
        );

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after validation"));
        Assertions.assertEquals(GateStatus.FAILED_VALIDATION, updatedGate.getStatus());
        verify(hookDispatchService, never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void reservedReworkRecoversItsOriginalFilePolicyAndInstruction() throws Exception {
        var gate = newReviewGate("frozen-rework-policy");
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        Path untracked = Path.of(run.getWorkspaceRoot(), "main", "unaccepted.txt");
        Files.writeString(untracked, "must be discarded");
        org.mockito.Mockito.doThrow(new ConflictException("pause after reservation")).doCallRealMethod()
                .when(inputRevisitWorkspace).prepareRevisit(any(), any(), any(),
                        org.mockito.ArgumentMatchers.anyBoolean(), any());
        String key = UUID.randomUUID().toString();
        String body = objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.getResourceVersion(),
                "instruction", "Original instruction", "keep_changes", false, "session_policy", "new_session"));
        mockMvc.perform(post("/api/gates/{gateId}/request-rework", gate.getId())
                        .header("Idempotency-Key", key).header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(result -> Assertions.assertEquals("pause after reservation",
                        result.getResolvedException().getMessage()));
        Assertions.assertTrue(Files.exists(untracked));

        // Simulate a change to the live discussion after the intent has committed.
        persistInline(gate, null, "Unaccepted discussion edit", 1);

        var result = gateDecisionService.recoverFinalization(gate.getId());
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, result.gate().getStatus());
        Assertions.assertFalse(Files.exists(untracked), "Discard policy must come from the accepted intent");
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow().getStepSummaryJson());
        Assertions.assertEquals("Original instruction", summary.path("rework_instruction").asText());
        mockMvc.perform(post("/api/gates/{gateId}/request-rework", gate.getId())
                        .header("Idempotency-Key", key).header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    @Test
    void requestReworkDiscardResetsWorkspaceToCheckpoint() throws Exception {
        String marker = "DISCARD_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-discard",
                humanApprovalFlowYaml("gate-rework-discard", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before discard rework");
        Path untrackedPath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("docs").resolve("generated.tmp");
        Files.createDirectories(untrackedPath.getParent());
        Files.writeString(untrackedPath, "temporary generated artifact", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(untrackedPath), "Untracked file should exist before discard rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                "new_session",
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertFalse(afterRework.contains(marker), "Discard rework must reset workspace to checkpoint");
        Assertions.assertFalse(Files.exists(untrackedPath), "Discard rework must remove untracked files after reset");
        var restoreAudit = auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(
                runId, "revisit_workspace_restored").orElseThrow();
        var restorePayload = objectMapper.readTree(restoreAudit.getPayloadJson());
        Assertions.assertEquals("main", restorePayload.path("repositories").get(0).path("alias").asText());
        Assertions.assertTrue(auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(
                runId, "workspace_rollback_applied").isPresent());
    }

    @Test
    void requestReworkDiscardMissingPreAttemptLeavesGateOpenAndExecutionWaiting() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-missing-pre-attempt",
                humanApprovalFlowYaml("gate-rework-missing-pre-attempt", "MISSING_PRE_ATTEMPT"),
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

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                "new_session",
                List.of()
        );

        ConflictException ex = Assertions.assertThrows(
                ConflictException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
        Assertions.assertTrue(ex.getMessage().contains("PRE_ATTEMPT_SHA_NOT_FOUND"));

        GateInstanceEntity gateAfter = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateAfter.getStatus());

        NodeExecutionEntity gateExecutionAfter = nodeExecutionRepository
                .findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new IllegalStateException("Gate execution not found after failed rework"));
        Assertions.assertEquals(NodeExecutionStatus.WAITING_GATE, gateExecutionAfter.getStatus());
    }

    @Test
    void requestReworkDiscardDoesNotMoveWorkBranchOntoHiddenCheckpoint() throws Exception {
        String marker = "DISCARD_BRANCH_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-discard-branch-linearity",
                humanApprovalFlowYaml("gate-rework-discard-branch-linearity", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        NodeExecutionEntity targetExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-change")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-change not found"));
        String checkpointSha = targetExecution.getPreAttemptSha();
        Assertions.assertNotNull(checkpointSha, "Checkpoint SHA should be present before discard rework");

        Path workspaceRoot = Path.of(run.getWorkspaceRoot()).resolve("main");
        requestReworkViaApi(
                gate.getId(),
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false
        );

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        String currentBranch = runGit(workspaceRoot, "rev-parse", "--abbrev-ref", "HEAD");
        Assertions.assertEquals(run.getWorkBranch(), currentBranch);

        GitCommandResult containsResult = runGitAllowingFailure(workspaceRoot, "branch", "--contains", checkpointSha);
        Assertions.assertEquals(0, containsResult.exitCode(), "git branch --contains should succeed");
        Assertions.assertFalse(
                containsResult.output().contains(run.getWorkBranch()),
                "Hidden checkpoint commit must not become part of work branch ancestry after discard rollback"
        );
    }

    @Test
    void requestReworkKeepPreservesWorkspaceChanges() throws Exception {
        String marker = "KEEP_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-keep",
                humanApprovalFlowYaml("gate-rework-keep", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before keep rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Rework required",
                true,
                "new_session",
                List.of()
        );
        List<String> observed = observeDecision(runId, gate.getId());
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(List.of("QUEUED", "REWORK_REQUESTED", "implement-change"), observed);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(afterRework.contains(marker), "Keep rework must preserve workspace changes");
    }

    @Test
    void approveGateCreatesExpectedCommitSubject() throws Exception {
        String marker = "APPROVE_COMMIT_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-commit-subject",
                humanApprovalFlowYaml("gate-approve-commit-subject", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve commit subject");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        List<String> observed = observeDecision(runId, gate.getId());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(List.of("QUEUED", "APPROVED", "complete"), observed);

        String headSubject = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%s");
        Assertions.assertEquals(
                "hgdlc(approve): gate=" + gate.getId() + " run=" + runId,
                headSubject
        );
    }

    @Test
    void approveGateCommitExcludesHgsdlcButIncludesNormalChanges() throws Exception {
        String marker = "APPROVE_HGSDLC_EXCLUSION_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-hgsdlc-exclusion",
                humanApprovalFlowYaml("gate-approve-hgsdlc-exclusion", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve commit hgsdlc exclusion");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        // Normal changed file already exists (README.md, modified by the implement-change node).
        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
        Assertions.assertTrue(Files.exists(readmePath), "README.md should exist as a normal tracked file change");

        // Additionally place a file under .hgsdlc/ to simulate a display-only run artifact.
        Path hgsdlcArtifactPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve("review-change")
                .resolve("attempt-1")
                .resolve("summary.md");
        Files.createDirectories(hgsdlcArtifactPath.getParent());
        Files.writeString(hgsdlcArtifactPath, "# Summary\n\nDisplay-only artifact, must never be committed.\n", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(hgsdlcArtifactPath), ".hgsdlc artifact file should exist before approve");

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String committedPaths = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "show", "--name-only", "--pretty=format:", "HEAD");
        List<String> committedFiles = committedPaths.lines()
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();

        Assertions.assertTrue(
                committedFiles.contains("README.md"),
                "Approve commit must include normal changed file README.md, got: " + committedFiles
        );
        Assertions.assertTrue(
                committedFiles.stream().noneMatch(path -> path.startsWith(".hgsdlc/")),
                "Approve commit must NOT include any .hgsdlc/** path (display != commit), got: " + committedFiles
        );

        // The .hgsdlc artifact file must still exist on disk (only excluded from git, not deleted).
        Assertions.assertTrue(Files.exists(hgsdlcArtifactPath), ".hgsdlc artifact should remain on disk after approve commit");
    }

    @Test
    void approveGateWithoutWorkspaceChangesCreatesEmptyCommit() throws Exception {
        var flow = createPublishedFlow(
                "gate-approve-allow-empty",
                humanApprovalNoChangesFlowYaml("gate-approve-allow-empty"),
                "prepare-review"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve without file changes");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String headBefore = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "rev-parse", "--verify", "HEAD");

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headAfter = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "rev-parse", "--verify", "HEAD");
        Assertions.assertNotEquals(headBefore, headAfter, "Approve should create a commit even with no staged changes");
    }

    @Test
    void approveGateCommitBodyIncludesNormalizedGateComment() throws Exception {
        String marker = "APPROVE_COMMENT_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-comment",
                humanApprovalFlowYaml("gate-approve-comment", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve with comment");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(
                gate.getResourceVersion(),
                "Line 1\r\nLine 2\rLine 3",
                List.of()
        );
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        Assertions.assertTrue(headBody.contains("Gate-Comment:\nLine 1\nLine 2\nLine 3"));
    }

    @Test
    void approveGateCommitBodyIncludesApproverUsername() throws Exception {
        String marker = "APPROVE_USER_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-user",
                humanApprovalFlowYaml("gate-approve-user", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve with approver username");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        Assertions.assertTrue(headBody.contains("Approved-By: flow-configurator"));
    }

    @Test
    void approveGateCommitBodySkipsGateCommentWhenCommentIsBlank() throws Exception {
        String marker = "APPROVE_BLANK_COMMENT_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-blank-comment",
                humanApprovalFlowYaml("gate-approve-blank-comment", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve blank comment");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "   ", List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        Assertions.assertFalse(headBody.contains("Gate-Comment:"));
    }

    @Test
    void approveGateCommitBodyTruncatesGateCommentToConfiguredLimit() throws Exception {
        String marker = "APPROVE_LONG_COMMENT_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-approve-long-comment",
                humanApprovalFlowYaml("gate-approve-long-comment", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Approve long comment");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String longComment = "X".repeat(1200);
        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), longComment, List.of());
        gateDecisionService.approveGate(gate.getId(), command, flowConfigurator);

        String headBody = runGit(Path.of(run.getWorkspaceRoot()).resolve("main"), "log", "-1", "--pretty=%B");
        int blockIndex = headBody.indexOf("Gate-Comment:\n");
        Assertions.assertTrue(blockIndex >= 0, "Gate-Comment block should exist");
        String expectedTrailer = "HGSDLC-Approval-Operation: " + runId + ":" + gate.getId() + ":direct";
        int trailerIndex = headBody.indexOf("\n\n" + expectedTrailer, blockIndex);
        Assertions.assertTrue(trailerIndex > blockIndex, "approval operation trailer should follow the comment");
        String commentValue = headBody.substring(
                blockIndex + "Gate-Comment:\n".length(),
                trailerIndex
        ).trim();
        Assertions.assertEquals(400, commentValue.length());
        Assertions.assertEquals("X".repeat(400), commentValue);
        Assertions.assertTrue(headBody.lines().anyMatch(expectedTrailer::equals));
    }

    @Test
    void discardReworkRetainsDownstreamCheckpointAndCreatesNewAttemptRef() throws Exception {
        String markerOne = "CHAIN_ONE_" + UUID.randomUUID().toString().substring(0, 8);
        String markerTwo = "CHAIN_TWO_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-downstream-checkpoint-recreate",
                twoStageApprovalFlowYaml("gate-downstream-checkpoint-recreate", markerOne, markerTwo),
                "implement-one"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Checkpoint invalidate");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity firstGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertEquals("review-one", firstGate.getNodeId());

        approveGateViaApi(firstGate.getId(), firstGate.getResourceVersion(), "Approve first gate");

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertEquals("review-two", secondGate.getNodeId());

        NodeExecutionEntity firstSecondNodeExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-two")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-two not found"));
        String firstCheckpointSha = firstSecondNodeExecution.getPreAttemptSha();
        String firstCheckpointRef = firstSecondNodeExecution.getCheckpointRef();
        Assertions.assertNotNull(firstCheckpointSha, "First checkpoint SHA should be present");
        Assertions.assertNotNull(firstCheckpointRef, "First checkpoint ref should be present");
        String resolvedFirstRefSha = runGit(
                Path.of(waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE).getWorkspaceRoot()).resolve("main"),
                "rev-parse",
                "--verify",
                firstCheckpointRef + "^{commit}"
        );
        Assertions.assertEquals(firstCheckpointSha, resolvedFirstRefSha);

        requestReworkViaApi(
                secondGate.getId(),
                secondGate.getResourceVersion(),
                "Discard to first node",
                "Rework from start",
                false
        );

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        RunEntity returnedRun = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity returnedFirstGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertEquals("review-one", returnedFirstGate.getNodeId());

        GitCommandResult ancestryOutput = runGitAllowingFailure(
                Path.of(returnedRun.getWorkspaceRoot()).resolve("main"),
                "branch",
                "--contains",
                firstCheckpointSha
        );
        Assertions.assertEquals(0, ancestryOutput.exitCode(), "git branch --contains should succeed");
        Assertions.assertFalse(
                ancestryOutput.output().contains(returnedRun.getWorkBranch()),
                "Invalidated downstream checkpoint must not become part of work branch ancestry"
        );

        NodeExecutionEntity invalidatedExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-two")
                .orElseThrow(() -> new IllegalStateException("Execution for implement-two not found after invalidation"));
        Assertions.assertEquals(firstCheckpointSha, invalidatedExecution.getPreAttemptSha(),
                "Historical checkpoint SHA must remain available");
        Assertions.assertEquals(firstCheckpointRef, invalidatedExecution.getCheckpointRef(),
                "Historical checkpoint ref must remain available");
        Assertions.assertEquals(Boolean.FALSE, invalidatedExecution.getCurrentLine());
        Assertions.assertEquals(firstCheckpointSha, runGit(
                Path.of(returnedRun.getWorkspaceRoot()).resolve("main"), "rev-parse", "--verify",
                firstCheckpointRef + "^{commit}"));

        approveGateViaApi(returnedFirstGate.getId(), returnedFirstGate.getResourceVersion(), "Approve second pass");

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity returnedSecondGate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertEquals("review-two", returnedSecondGate.getNodeId());

        NodeExecutionEntity secondSecondNodeExecution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "implement-two")
                .orElseThrow(() -> new IllegalStateException("Second execution for implement-two not found"));
        Assertions.assertNotNull(secondSecondNodeExecution.getPreAttemptSha(), "Checkpoint should be recreated");
        Assertions.assertNotNull(secondSecondNodeExecution.getCheckpointRef(), "Checkpoint ref should be recreated");
        Assertions.assertNotEquals(firstCheckpointRef, secondSecondNodeExecution.getCheckpointRef(),
                "Each downstream attempt must have its own checkpoint ref");
    }

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository inputAuditRows;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository inputGateRows;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void inputDiscussionFirstCommitsRootOrReplyBeforeSubmitClosesGate(boolean reply) throws Exception {
        var fixture = artifactInputGate("input-discussion-before-submit-" + reply);
        var gate = fixture.gate();
        var root = reply ? discussions.create(gate.getId(), fixture.comment(), flowConfigurator) : null;
        var saved = new CountDownLatch(1);
        var submitLockRequested = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        org.mockito.stubbing.Answer<Object> holdSavedMessage = invocation -> {
            var result = invocation.callRealMethod();
            saved.countDown();
            Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            return result;
        };
        if (reply) doAnswer(holdSavedMessage).when(reviewComments).saveReply(any());
        else doAnswer(holdSavedMessage).when(reviewComments).save(any());
        var gateTarget = org.springframework.test.util.AopTestUtils
                .<ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository>getUltimateTargetObject(inputGateRows);
        doAnswer(invocation -> {
            submitLockRequested.countDown();
            return invocation.callRealMethod();
        }).when(gateTarget).findByIdForUpdate(gate.getId());
        var message = java.util.concurrent.CompletableFuture.supplyAsync(() -> reply
                ? discussions.reply(gate.getId(), root.getId(),
                        new ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand("reply before submit", UUID.randomUUID()),
                        flowConfigurator).getId()
                : discussions.create(gate.getId(), fixture.comment(), flowConfigurator).getId());
        Assertions.assertTrue(saved.await(10, TimeUnit.SECONDS));
        var submit = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                gateDecisionService.submitInput(gate.getId(), inputCommand(gate, "submitted answer"), flowConfigurator));
        try {
            Assertions.assertTrue(submitLockRequested.await(10, TimeUnit.SECONDS));
            Assertions.assertFalse(submit.isDone(), "Submit must wait for the accepted discussion transaction");
        } finally { release.countDown(); }
        UUID acceptedId = message.get(20, TimeUnit.SECONDS);
        Assertions.assertEquals(GateStatus.SUBMITTED, submit.get(20, TimeUnit.SECONDS).gate().getStatus());
        var history = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId());
        Assertions.assertEquals(1, history.size());
        if (reply) Assertions.assertTrue(history.getFirst().getReplies().stream().anyMatch(item -> acceptedId.equals(item.getId())));
        else Assertions.assertEquals(acceptedId, history.getFirst().getId());
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        Assertions.assertFalse(summary.has("rework_instruction"));
        Assertions.assertTrue(reviewCycles.findByGateId(gate.getId()).isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void inputSubmitFirstMakesNewRootOrReplyWaitThenRejectsAfterClosure(boolean reply) throws Exception {
        var fixture = artifactInputGate("input-submit-before-discussion-" + reply);
        var gate = fixture.gate();
        var root = reply ? discussions.create(gate.getId(), fixture.comment(), flowConfigurator) : null;
        var closing = new CountDownLatch(1);
        var discussionLockRequested = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            ru.hgd.sdlc.domain.execution.AuditEventEntity event = invocation.getArgument(0);
            if ("gate_input_submitted".equals(event.getEventType()) && gate.getId().equals(event.getGateId())) {
                closing.countDown();
                Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            }
            return invocation.callRealMethod();
        }).when(inputAuditRows).save(any());
        var gateTarget = org.springframework.test.util.AopTestUtils
                .<ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository>getUltimateTargetObject(inputGateRows);
        doAnswer(invocation -> {
            discussionLockRequested.countDown();
            return invocation.callRealMethod();
        }).when(gateTarget).findByIdForShare(gate.getId());
        var submit = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                gateDecisionService.submitInput(gate.getId(), inputCommand(gate, "submitted answer"), flowConfigurator));
        Assertions.assertTrue(closing.await(10, TimeUnit.SECONDS));
        var message = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                if (reply) discussions.reply(gate.getId(), root.getId(),
                        new ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand("late reply", UUID.randomUUID()), flowConfigurator);
                else discussions.create(gate.getId(), fixture.comment(), flowConfigurator);
                return false;
            } catch (ConflictException expected) { return true; }
        });
        try {
            Assertions.assertTrue(discussionLockRequested.await(10, TimeUnit.SECONDS));
            Assertions.assertFalse(message.isDone(), "Discussion must wait for the input closure transaction");
        } finally { release.countDown(); }
        Assertions.assertEquals(GateStatus.SUBMITTED, submit.get(20, TimeUnit.SECONDS).gate().getStatus());
        Assertions.assertTrue(message.get(20, TimeUnit.SECONDS), "New discussion must conflict after successful Submit");
        var history = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId());
        Assertions.assertEquals(reply ? 1 : 0, history.size());
        if (reply) Assertions.assertTrue(history.getFirst().getReplies().isEmpty());
        Assertions.assertTrue(reviewCycles.findByGateId(gate.getId()).isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void inputArtifactReworkUsesLegacyOrExplicitInstructionWithoutReviewerCycle(boolean explicit) throws Exception {
        var fixture = artifactInputGate("input-artifact-rework-" + explicit);
        var gate = fixture.gate();
        var root = discussions.create(gate.getId(), fixture.comment(), flowConfigurator);
        discussions.reply(gate.getId(), root.getId(),
                new ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand("artifact reply", UUID.randomUUID()), flowConfigurator);
        String selected = "  selected feedback\n exact formatting  ";
        gateDecisionService.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                null, selected, true, "new_session", List.of(), explicit), flowConfigurator);
        var closed = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        String effective = objectMapper.readTree(closed.getPayloadJson()).path("instruction").asText();
        if (explicit) Assertions.assertEquals(selected, effective);
        else {
            Assertions.assertTrue(effective.contains("artifact root"));
            Assertions.assertTrue(effective.contains("artifact reply"));
            Assertions.assertTrue(effective.contains(fixture.comment().artifactContext().workspacePath()));
        }
        Assertions.assertNull(root.getReviewCycleId());
        Assertions.assertTrue(reviewCycles.findByGateId(gate.getId()).isEmpty());
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        Assertions.assertEquals(effective, summary.path("rework_instruction").asText());
    }

    @Test
    void inputCommentFirstRejectsDiscardBeforeWorkspacePreparation() throws Exception {
        var fixture = artifactInputGate("input-comment-before-discard");
        var gate = fixture.gate();
        var saved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            saved.countDown();
            Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            return result;
        }).when(reviewComments).save(any());
        var comment = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                discussions.create(gate.getId(), fixture.comment(), flowConfigurator));
        Assertions.assertTrue(saved.await(10, TimeUnit.SECONDS));
        var rework = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                gateDecisionService.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                        null, "discard", false, "new_session", List.of()), flowConfigurator);
                return false;
            } catch (ValidationException expected) { return true; }
        });
        try { Assertions.assertFalse(rework.isDone()); }
        finally { release.countDown(); }
        Assertions.assertNotNull(comment.get(20, TimeUnit.SECONDS).getId());
        Assertions.assertTrue(rework.get(20, TimeUnit.SECONDS));
        verify(inputRevisitWorkspace, never()).prepareInputGateRework(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        Assertions.assertEquals(GateStatus.AWAITING_INPUT, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    @Test
    void inputReworkFirstBlocksNewDiscussionUntilClosureThenRejectsIt() throws Exception {
        var fixture = artifactInputGate("input-rework-before-comment");
        var gate = fixture.gate();
        var preparing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            preparing.countDown();
            Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(inputRevisitWorkspace).prepareInputGateRework(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        var rework = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                gateDecisionService.requestRework(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                        null, "discard", false, "new_session", List.of()), flowConfigurator));
        Assertions.assertTrue(preparing.await(10, TimeUnit.SECONDS));
        var started = new CountDownLatch(1);
        var comment = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            started.countDown();
            try { discussions.create(gate.getId(), fixture.comment(), flowConfigurator); return false; }
            catch (ConflictException expected) { return true; }
        });
        try {
            Assertions.assertTrue(started.await(10, TimeUnit.SECONDS));
            Assertions.assertFalse(comment.isDone());
        } finally { release.countDown(); }
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, rework.get(20, TimeUnit.SECONDS).gate().getStatus());
        Assertions.assertTrue(comment.get(20, TimeUnit.SECONDS));
        Assertions.assertTrue(reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).isEmpty());
    }

    private record ArtifactInputFixture(GateInstanceEntity gate,
            ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand comment) {}

    private ArtifactInputFixture artifactInputGate(String name) throws Exception {
        var flow = createPublishedFlow(name, humanInputReworkFlowYaml(name, "INPUT_ARTIFACT_MARKER"), "draft-questions");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Artifact feedback");
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        String path = ".hgsdlc/nodes/fixture/attempt-1/report.md";
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(gate.getPayloadJson());
        payload.putArray("run_scope_changes").addObject().put("path", path).put("status", "added");
        gate.setPayloadJson(payload.toString());
        gate = gateInstanceRepository.save(gate);
        Path source = Path.of(run.getWorkspaceRoot()).resolve(path);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "artifact text\n");
        var command = new ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand(null, null,
                null, null, null, null, null,
                new ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.SelectionRange(1, 1, 1, 9),
                "artifact", "artifact root", UUID.randomUUID(),
                new ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.ArtifactContext(path,
                        ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256("artifact text\n")));
        return new ArtifactInputFixture(gate, command);
    }

    @Test
    void requestReworkForHumanInputKeepIsAllowed() throws Exception {
        String marker = "INPUT_KEEP_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-input-rework-keep",
                humanInputReworkFlowYaml("gate-input-rework-keep", marker),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        Path readmePath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("README.md");
        String beforeRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(beforeRework.contains(marker), "Marker should exist before keep rework on human_input");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Regenerate questions with better structure",
                true,
                "new_session",
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, updatedGate.getStatus());
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals("keep", payload.path("mode").asText());
        Assertions.assertEquals("Regenerate questions with better structure", payload.path("instruction").asText());

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(afterRework.contains(marker), "Keep rework must preserve workspace changes");
    }

    @Test
    void requestReworkForHumanInputDiscardResetsToCheckpoint() throws Exception {
        String marker = "INPUT_DISCARD_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-input-rework-discard",
                humanInputReworkFlowYaml("gate-input-rework-discard", marker),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        Path untrackedPath = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("docs").resolve("human-input.tmp");
        Files.createDirectories(untrackedPath.getParent());
        Files.writeString(untrackedPath, "temporary generated artifact", StandardCharsets.UTF_8);
        Assertions.assertTrue(Files.exists(untrackedPath), "Untracked file should exist before discard rework");

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Regenerate questions from checkpoint",
                false,
                "new_session",
                List.of()
        );
        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, updatedGate.getStatus());
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertEquals("discard", payload.path("mode").asText());
        Assertions.assertFalse(Files.exists(untrackedPath), "Discard rework must remove untracked files after reset");
    }

    @Test
    void requestReworkDiscardRejectsInvalidSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-discard-ignore-policy",
                humanApprovalFlowYaml("gate-rework-discard-ignore-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Discard should ignore policy");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Discard changes",
                "Rework required",
                false,
                "invalid_policy_value",
                List.of()
        );

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkSharedModeRejectsNewSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-shared-ignore-policy",
                humanApprovalFlowYaml("gate-rework-shared-ignore-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Shared mode should reject new session policy",
                "shared_run_session"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs rework",
                "Rework required",
                true,
                "new_session",
                List.of()
        );

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );

        Assertions.assertTrue(ex.getMessage().contains(
                "session_policy must be resume_previous_session when ai_session_mode=shared_run_session"
        ));
    }

    @Test
    void requestReworkSharedModeAllowsMissingSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-shared-missing-policy",
                humanApprovalFlowYaml("gate-rework-shared-missing-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Shared mode allows missing policy",
                "shared_run_session"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs rework",
                "Rework required",
                true,
                null,
                List.of()
        );

        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after shared rework"));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, updatedGate.getStatus());
    }

    @Test
    void requestReworkAtStartNodeKeepsFeatureRequestAndStagesReworkInstruction() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-start-node-context",
                humanApprovalFlowYaml("gate-rework-start-node-context", "MARKER"),
                "implement-change"
        );

        String initialFeatureRequest = "Implement and review";
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), initialFeatureRequest);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String reworkInstruction = "Make exactly five clarification questions";
        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs update",
                reworkInstruction,
                true,
                "new_session",
                List.of()
        );

        gateDecisionService.requestRework(gate.getId(), command, flowConfigurator);

        RunEntity updatedRun = runRepository.findById(runId)
                .orElseThrow(() -> new IllegalStateException("Run not found after rework"));
        Assertions.assertEquals(initialFeatureRequest, updatedRun.getFeatureRequest());

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after rework"));
        JsonNode payload = objectMapper.readTree(updatedGate.getPayloadJson());
        Assertions.assertTrue(payload.path("instruction").asText().contains(reworkInstruction));
        Assertions.assertTrue(payload.path("instruction").asText().contains("Needs update"));
    }

    @Test
    void requestReworkIsolatedKeepRequiresSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-isolated-policy-required",
                humanApprovalFlowYaml("gate-rework-isolated-policy-required", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Policy is required");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Keep changes",
                "Rework required",
                true,
                null,
                List.of()
        );

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkRequiresKeepChangesFlag() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-keep-required",
                humanApprovalFlowYaml("gate-rework-keep-required", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "keep_changes is required");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ReworkGateCommand command = new ReworkGateCommand(
                gate.getResourceVersion(),
                "Needs update",
                "Rework required",
                null,
                "new_session",
                List.of()
        );

        Assertions.assertThrows(
                ValidationException.class,
                () -> gateDecisionService.requestRework(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void approveDefaultsToTeamMemberAndAllowsPlatformOperatorWhenAssigneeMissing() throws Exception {
        String marker = "DEFAULT_APPROVER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-default-tech-approver-approval",
                humanApprovalFlowYamlWithoutAllowedRoles("gate-default-tech-approver-approval", marker),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        Assertions.assertDoesNotThrow(() -> gateDecisionService.approveGate(gate.getId(), command, flowConfigurator));

        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondRunId = createRunViaApi(token, secondProject.getId(), flow.getCanonicalName(), "Implement and review again");
        waitForRunStatus(secondRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(secondRunId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertDoesNotThrow(() -> gateDecisionService.approveGate(
                        secondGate.getId(),
                        new ApproveGateCommand(secondGate.getResourceVersion(), "Approve", List.of()),
                        techApprover
                )
        );
    }

    @Test
    void submitInputDefaultsToTechApproverAndAllowsPlatformOperatorWhenAllowedRolesMissing() throws Exception {
        var flow = createPublishedFlow(
                "gate-default-tech-approver-input",
                humanInputFlowYamlWithoutAllowedRoles("gate-default-tech-approver-input"),
                "draft-questions"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path questionsPath = Path.of(run.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(gate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String editedContent = Files.readString(questionsPath, StandardCharsets.UTF_8) + "\nQ2: answer\n";

        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact(
                        "questions",
                        "questions.md",
                        "run",
                        encodeBase64(editedContent)
                )),
                "Answers"
        );

        Assertions.assertDoesNotThrow(() -> gateDecisionService.submitInput(gate.getId(), command, flowConfigurator));

        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondRunId = createRunViaApi(token, secondProject.getId(), flow.getCanonicalName(), "Collect details again");
        RunEntity secondRun = waitForRunStatus(secondRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(secondRunId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path secondQuestionsPath = Path.of(secondRun.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(secondGate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String secondEditedContent = Files.readString(secondQuestionsPath, StandardCharsets.UTF_8) + "\nQ2: answer\n";
        Assertions.assertDoesNotThrow(() -> gateDecisionService.submitInput(
                        secondGate.getId(),
                        new SubmitInputCommand(
                                secondGate.getResourceVersion(),
                                List.of(new SubmittedArtifact(
                                        "questions",
                                        "questions.md",
                                        "run",
                                        encodeBase64(secondEditedContent)
                                )),
                                "Answers"
                        ),
                        techApprover
                )
        );
    }

    @Test
    void submitInputWritesEditToRealWorkspaceFileWhenNodeProducedIt() throws Exception {
        var flow = createPublishedFlow("gate-real-file", humanInputRealFileFlowYaml("gate-real-file"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        // Команда реально записала questions.md в воркспейс → правка должна уйти именно туда.
        Path realFile = Path.of(run.getWorkspaceRoot()).resolve("main").resolve("questions.md");
        Assertions.assertTrue(Files.exists(realFile), "command should have written the real questions.md");

        String edited = "Q1: my answer\n";
        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64(edited))),
                "Answered"
        );

        gateDecisionService.submitInput(gate.getId(), command, flowConfigurator);

        // Правка сохранена в РЕАЛЬНЫЙ файл воркспейса, а не в run-scope staged-манифест.
        Assertions.assertEquals(edited, Files.readString(realFile, StandardCharsets.UTF_8));
    }

    // Вариант флоу, где command реально пишет questions.md в воркспейс (echo > file), а не только
    // объявляет produced_artifact. Для проверки, что human_input submit правит РЕАЛЬНЫЙ файл.
    private String humanInputRealFileFlowYaml(String flowId) {
        return humanInputFlowYaml(flowId).replace("echo \"prepare questions\"", "echo 'Q1?' > questions.md");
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

    private String humanApprovalFlowYaml(String flowId, String marker) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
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
                      echo "%s" >> README.md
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
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, marker);
    }

    private String humanApprovalNoChangesFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Approval No Changes Flow
                description: Runtime human approval flow without workspace changes
                status: published
                start_node_id: prepare-review
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: prepare-review
                    title: Prepare Review
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "ready for review"
                    produced_artifacts: []
                    expected_mutations: []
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
                      transition: prepare-review
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanInputFlowYamlWithoutAllowedRoles(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Flow
                description: Runtime human input flow
                status: published
                start_node_id: draft-questions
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

    private String takeoverPreserveRunArtifactsFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Takeover Preserve Run Artifacts Flow
                description: Ensure takeover completion does not delete run-scoped artifacts
                status: published
                start_node_id: write-plan
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: write-plan
                    title: Write Plan
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "plan for takeover" > implementation-plan.md
                    produced_artifacts:
                      - scope: run
                        path: implementation-plan.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: review-plan
                    on_failure:
                      transition: complete

                  - id: review-plan
                    title: Review Plan
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review the plan.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: apply-plan
                    on_rework:
                      transition: write-plan
                    assignee: TEAM_MEMBER

                  - id: apply-plan
                    title: Apply Plan
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: write-plan
                        path: implementation-plan.md
                        scope: run
                        required: true
                        modifiable: false
                        transfer_mode: by_ref
                    instruction: |
                      echo "apply plan"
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
                """.formatted(flowId, flowId);
    }

    private String humanApprovalFlowYamlWithoutAllowedRoles(String flowId, String marker) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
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
                      echo "%s" >> README.md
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

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, marker);
    }

    private String twoStageApprovalFlowYaml(String flowId, String markerOne, String markerTwo) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Two Stage Approval Flow
                description: Downstream checkpoint invalidation flow
                status: published
                start_node_id: implement-one
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-one
                    title: Implement One
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: review-one
                    on_failure:
                      transition: complete

                  - id: review-one
                    title: Review One
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review first step.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: implement-two
                    on_rework:
                      transition: implement-one
                    assignee: TEAM_MEMBER

                  - id: implement-two
                    title: Implement Two
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "%s" >> CHANGELOG.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: CHANGELOG.md
                        required: true
                    on_success:
                      transition: review-two
                    on_failure:
                      transition: complete

                  - id: review-two
                    title: Review Two
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review second step.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-one
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId, markerOne, markerTwo);
    }

    private void approveGateViaApi(UUID gateId, long expectedVersion, String comment) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of(
                        "expected_gate_version", expectedVersion,
                        "comment", comment,
                        "reviewed_artifact_version_ids", List.of()
                )
        );
        mockMvc.perform(post("/api/gates/{gateId}/approve", gateId)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private void requestReworkViaApi(
            UUID gateId,
            long expectedVersion,
            String comment,
            String instruction,
            boolean keepChanges
    ) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of(
                        "expected_gate_version", expectedVersion,
                        "comment", comment,
                        "instruction", instruction,
                        "keep_changes", keepChanges,
                        "session_policy", "new_session",
                        "reviewed_artifact_version_ids", List.of()
                )
        );
        mockMvc.perform(post("/api/gates/{gateId}/request-rework", gateId)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private String runGit(Path workDir, String... args) throws IOException, InterruptedException {
        GitCommandResult result = runGitAllowingFailure(workDir, args);
        if (result.exitCode() != 0) {
            throw new IllegalStateException("Git command failed: git " + String.join(" ", args) + "\n" + result.output());
        }
        return result.output();
    }

    private GitCommandResult runGitAllowingFailure(Path workDir, String... args) throws IOException, InterruptedException {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        return new GitCommandResult(exitCode, output.trim());
    }

    private record GitCommandResult(int exitCode, String output) {
    }
}
