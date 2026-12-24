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
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.runtime.support.ScheduledRunTestFixtures;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.GateReviewService;
import ru.hgd.sdlc.application.execution.command.StartGateReviewCommand;
import ru.hgd.sdlc.application.execution.command.SubmitGateReviewDecisionCommand;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.auth.TeamRole;
import java.util.concurrent.Executors;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeGateDecisionServiceTest extends RuntimeIntegrationTestBase {
    private static final String ORIGINAL_FORM = "{\"kind\":\"human-form\",\"fields\":["
            + "{\"id\":\"channel\",\"label\":\"Channel?\",\"value\":null},"
            + "{\"id\":\"count\",\"label\":\"\",\"value\":null},"
            + "{\"id\":\"events\",\"value\":null},"
            + "{\"id\":\"notes\",\"value\":null},"
            + "{\"id\":\"details\"}]}";

    private static final String FILLED_FORM = """
            {
              "kind": "human-form",
              "title": "Settings",
              "fields": [
                {"id":"channel","label":"Channel?","value":"Email"},
                {"id":"count","label":"","value":12.5},
                {"id":"events","value":["created","updated"]},
                {"id":"notes","value":null},
                {"id":"details"}
              ]
            }
            """;

    private static final String FORM_ANSWERS = """
            [
              {"question":"Channel?","answer":"Email"},
              {"question":"count","answer":12.5},
              {"question":"events","answer":["created","updated"]},
              {"question":"notes","answer":null},
              {"question":"details","answer":null}
            ]
            """;

    @MockBean
    private HookDispatchService hookDispatchService;

    @org.springframework.beans.factory.annotation.Autowired private OwnedGateAdmission admission;
    @org.springframework.beans.factory.annotation.Autowired private RunStepService steps;
    @org.springframework.beans.factory.annotation.Autowired private WorkerRegistrationSession worker;
    @org.springframework.beans.factory.annotation.Autowired private RunWorkerQueueRepository queue;
    @org.springframework.beans.factory.annotation.Autowired private OwnedRunStopService stops;
    @org.springframework.beans.factory.annotation.Autowired private GateReviewService reviews;
    @org.springframework.beans.factory.annotation.Autowired private ru.hgd.sdlc.application.execution.service.HumanTakeoverService takeovers;
    @MockBean private RunWakeUseCase wakeups;
    @SpyBean private ExecutionRunRepository spiedRuns;
    @org.springframework.beans.factory.annotation.Autowired private ExecutionRunScheduleRepository schedules;
    @org.springframework.beans.factory.annotation.Autowired private OwnedGateInputRepository pendingInputs;
    @org.springframework.beans.factory.annotation.Autowired private ExecutionArtifactVersionRepository artifactVersions;
    @org.springframework.beans.factory.annotation.Autowired private ArtifactPathResolver artifactPaths;
    @org.springframework.beans.factory.annotation.Autowired private ru.hgd.sdlc.application.execution.service.RunCodeEditService codeEdits;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private String token;
    private Project project;
    private User flowConfigurator;
    private User techApprover;

    @org.springframework.beans.factory.annotation.Autowired
    void setNodeExecutionRepository(ExecutionNodeExecutionRepository nodeExecutionRepository) {
        this.nodeExecutionRepository = nodeExecutionRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository reviewCycles;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository reviewComments;

    @org.springframework.beans.factory.annotation.Autowired
    private ru.hgd.sdlc.application.execution.service.GateReviewCommentService discussions;

    @org.springframework.boot.test.mock.mockito.SpyBean
    private ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService inputRevisitWorkspace;


    @ParameterizedTest
    @ValueSource(strings = {"direct", "automatic", "final"})
    void reworkBuildsAllGateCommentsAndUsesOriginalOrExplicitPolicies(String mode) throws Exception {
        var gate = newReviewGate("comment-rework-" + mode,
                mode.equals("final") ? "shared_run_session" : "isolated_attempt_sessions");
        persistInline(gate, null, "Before cycle", 1);
        if (!mode.equals("direct")) {
            var verdict = mode.equals("automatic") ? GateReviewVerdict.REWORK : GateReviewVerdict.APPROVE;
            var started = reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), verdict,
                    "Initial review", verdict == GateReviewVerdict.REWORK
                    ? new ReworkGateCommand(null, null, "Keep original instruction", true, "new_session", List.of()) : null,
                    UUID.randomUUID()), techApprover);
            persistInline(gate, started.cycle().id(), "During cycle", 2);
            var reviewer = reviewer();
            var voted = reviews.acceptOwnedReviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(
                    started.cycle().version(), TeamRole.QA, GateReviewVerdict.REWORK, "Reviewer verdict feedback", UUID.randomUUID()), reviewer).orElseThrow();
            Assertions.assertEquals(mode.equals("automatic") ? 202 : 200, voted.status());
        }
        if (mode.equals("automatic")) {
            Assertions.assertTrue(applyPending(gate.getRunId()));
        } else {
            gate = savedGate(gate.getId());
            reworkAndApply(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                    "Explicit comment", "Explicit instruction", true,
                    mode.equals("final") ? "resume_previous_session" : "new_session", List.of()), techApprover);
        }
        var payload = objectMapper.readTree(savedGate(gate.getId()).getPayloadJson());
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
        approveAndApply(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of()), techApprover);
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
        approveAndApply(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "Direct", List.of()), flowConfigurator);
        Assertions.assertTrue(reviewCycles.findByGateId(gate.getId()).isEmpty());
        Assertions.assertEquals("role_review_v1", objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson()).path("human_approval_contract").asText());
    }

    @Test
    void republishedFlowCannotChangeSnapshotAssigneeOrReviewers() throws Exception {
        var gate = newReviewGate("snapshot-republish");
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        // A new immutable catalog version of the same Flow has different assignment metadata.
        var next = flowVersionRepository.findAllByOrderBySavedAtDesc().stream()
                .filter(row -> row.getCanonicalName().equals(run.getFlowCanonicalName())).findFirst().orElseThrow();
        next.setId(UUID.randomUUID());
        next.setVersion("2.0");
        next.setCanonicalName(next.getFlowId() + "@2.0");
        next.setSourcePath("flows/" + next.getFlowId() + "/2.0");
        next.setResourceVersion(0L);
        next.setFlowYaml(next.getFlowYaml().replace("\"1.0\"", "\"2.0\"").replace("@1.0", "@2.0")
                .replace("reviewers: [QA]", "assignee: DEV\n    reviewers: [SA]"));
        next.setChecksum(ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(next.getFlowYaml()));
        next = flowVersionRepository.save(next);
        Assertions.assertEquals("snapshot-republish@2.0", next.getCanonicalName());
        Assertions.assertTrue(next.getFlowYaml().contains("reviewers: [SA]"));
        Assertions.assertEquals("TEAM_MEMBER", gate.getAssigneeRole());
        Assertions.assertEquals("QA", objectMapper.readTree(gate.getPayloadJson()).path("reviewers").get(0).asText());
        var result = approveAndApply(gate.getId(), new ApproveGateCommand(gate.getResourceVersion(), "Snapshot role", List.of()), techApprover);
        Assertions.assertEquals(GateStatus.APPROVED, result.getStatus());
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        Assertions.assertEquals("TEAM_MEMBER", summary.path("assignee_role").asText());
        Assertions.assertEquals("QA", summary.path("reviewers").get(0).asText());
        Assertions.assertEquals(run.getFlowSnapshotJson(), runRepository.findById(run.getId()).orElseThrow().getFlowSnapshotJson());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(GateReviewVerdict.class)
    void persistedMatchingOutcomeUsesExistingTransitionWithSystemAudit(GateReviewVerdict verdict) throws Exception {
        var gate = newReviewGate("system-" + verdict.name().toLowerCase());
        var savedUsername = techApprover.getUsername();
        techApprover.setUsername("deleted-original-assignee");
        var started = reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), verdict,
                "initial", verdict == GateReviewVerdict.REWORK ? new ReworkGateCommand(null, null, "repair", true, "new_session", List.of()) : null,
                UUID.randomUUID()), techApprover);
        techApprover.setUsername(savedUsername);
        var reviewer = reviewer();
        var command = new SubmitGateReviewDecisionCommand(started.cycle().version(), TeamRole.QA, verdict, null, UUID.randomUUID());
        var original = reviews.acceptOwnedReviewDecision(gate.getId(), command, reviewer).orElseThrow();
        Assertions.assertEquals(202, original.status());
        Assertions.assertThrows(ConflictException.class, () -> admission.acceptApproval(gate.getId(),
                new ApproveGateCommand(savedGate(gate.getId()).getResourceVersion(), "Operator", List.of()), UUID.randomUUID().toString(), flowConfigurator));
        Assertions.assertThrows(ConflictException.class, () -> takeovers.startOwnedTakeover(
                queue.findOwnedRun(worker.identity(), gate.getRunId()).orElseThrow().fence(), gate.getId(),
                new ru.hgd.sdlc.application.execution.command.StartTakeoverCommand(savedGate(gate.getId()).getResourceVersion(),
                        "Takeover", "local", UUID.randomUUID()), flowConfigurator));
        Assertions.assertTrue(applyPending(gate.getRunId()));
        var result = savedGate(gate.getId());
        Assertions.assertEquals(verdict == GateReviewVerdict.APPROVE ? GateStatus.APPROVED : GateStatus.REWORK_REQUESTED, result.getStatus());
        String eventName = verdict == GateReviewVerdict.APPROVE ? "gate_approved" : "gate_rework_requested";
        var audit = auditEventRepository.findByRunIdOrderBySequenceNoAsc(gate.getRunId()).stream()
                .filter(event -> eventName.equals(event.getEventType())).findFirst().orElseThrow();
        Assertions.assertEquals(ru.hgd.sdlc.domain.execution.ActorType.SYSTEM, audit.getActorType());
        Assertions.assertEquals("gate-review-system", audit.getActorId());
        var payload = objectMapper.readTree(audit.getPayloadJson());
        Assertions.assertEquals(started.cycle().initiatedByUserId().toString(), payload.path("initial_actor_user_id").asText());
        Assertions.assertEquals("deleted-original-assignee", payload.path("initial_actor_username").asText());
        Assertions.assertEquals(original, reviews.acceptOwnedReviewDecision(gate.getId(), command, reviewer).orElseThrow());
        Assertions.assertEquals(result.getResourceVersion(), savedGate(gate.getId()).getResourceVersion());
        Assertions.assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(gate.getRunId()).stream()
                .filter(event -> eventName.equals(event.getEventType())).count());
    }

    @Test
    void finalPhaseAllowsDirectDecisionAndRetainsExistingCycle() throws Exception {
        var gate = newReviewGate("final-contract");
        var start = reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(),
                GateReviewVerdict.APPROVE, "initial", null, UUID.randomUUID()), techApprover);
        var vote = reviews.acceptOwnedReviewDecision(gate.getId(), new SubmitGateReviewDecisionCommand(start.cycle().version(),
                TeamRole.QA, GateReviewVerdict.REWORK, null, UUID.randomUUID()), reviewer()).orElseThrow();
        Assertions.assertEquals(200, vote.status());
        var current = savedGate(gate.getId());
        Assertions.assertEquals(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, current.getStatus());
        var result = approveAndApply(gate.getId(), new ApproveGateCommand(current.getResourceVersion(), "Final", List.of()), flowConfigurator);
        Assertions.assertEquals(GateStatus.APPROVED, result.getStatus());
        Assertions.assertEquals(start.cycle().id(), reviewCycles.findByGateId(gate.getId()).orElseThrow().getId());
    }

    private GateInstanceEntity newReviewGate(String name) throws Exception {
        return newReviewGate(name, "isolated_attempt_sessions");
    }

    private GateInstanceEntity newReviewGate(String name, String sessionMode) throws Exception {
        var flow = createPublishedFlow(name, humanApprovalFlowYaml(name, "NEW_REVIEW")
                .replace("assignee: TEAM_MEMBER", "reviewers: [QA]"), "implement-change");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Review contract", sessionMode);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        return waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Wait for human");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        Assertions.assertTrue(hookReceived.await(2, TimeUnit.SECONDS), "Gate waiting webhook was not received");
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_WAITING));
        Assertions.assertEquals(List.of("WAITING_GATE", input ? "AWAITING_INPUT" : "AWAITING_ASSIGNEE_DECISION"), observed);
    }

    @Test
    void submittedInputDispatchesDecisionAfterGateAndTransitionAreSaved() throws Exception {
        var flow = createPublishedFlow("gate-input-hook", humanInputFlowYaml("gate-input-hook"), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(gate.getPayloadJson());
        payload.putArray("worker_commands").addObject().put("command_id", "past-input").put("status", "CONFLICT");
        payload.putObject("future_field").put("version", 1);
        gate.setPayloadJson(objectMapper.writeValueAsString(payload));
        gate = gateInstanceRepository.save(gate);
        List<String> observed = observeDecision(runId, gate.getId());

        var command = new SubmitInputCommand(gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64("Q1: answered\n"))),
                "Answered");
        var key = UUID.randomUUID().toString();
        UUID inputGateId = gate.getId();
        var accepted = admission.acceptInput(inputGateId, command, key, flowConfigurator);
        Assertions.assertEquals(202, accepted.status());
        var fence = queue.findOwnedRun(worker.identity(), runId).orElseThrow().fence();
        Assertions.assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(fence));
        Assertions.assertEquals(accepted, admission.acceptInput(inputGateId, command, key, flowConfigurator));
        Assertions.assertThrows(ConflictException.class, () -> admission.acceptInput(inputGateId, command,
                UUID.randomUUID().toString(), flowConfigurator));
        Assertions.assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(fence));

        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(List.of("QUEUED", "SUBMITTED", "complete"), observed);
        var closed = objectMapper.readTree(gateInstanceRepository.findById(gate.getId()).orElseThrow().getPayloadJson());
        Assertions.assertEquals(payload.path("worker_commands").get(0), closed.path("worker_commands").get(0));
        Assertions.assertEquals(2, closed.path("worker_commands").size());
        Assertions.assertEquals("APPLIED", closed.path("worker_commands").get(1).path("status").asText());
        Assertions.assertEquals(payload.path("future_field"), closed.path("future_field"));
        Assertions.assertEquals("Answered", closed.path("comment").asText());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptedInputSurvivesLatePersistenceConflictWithoutDecisionHook(boolean jsonForm) throws Exception {
        String flowName = "input-persistence-conflict-" + jsonForm;
        var flow = createPublishedFlow(flowName, jsonForm
                ? humanInputFormFlowYaml(flowName, Map.of("questions.json", true))
                : humanInputFlowYaml(flowName), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        var waiting = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        UUID scheduleId = ScheduledRunTestFixtures.attach(fixtureContext, runId, "waiting_gate");
        String path = jsonForm ? "questions.json" : "questions.md";
        String content = jsonForm ? FILLED_FORM : "Answer";
        var file = inputSnapshot(gate, path);
        Path output = Path.of(waiting.getWorkspaceRoot()).resolve(file.path("workspace_path").asText());
        int initialVersionNo = inputArtifactVersion(gate, file.path("artifact_key").asText()).getVersionNo();
        var command = new SubmitInputCommand(gate.getResourceVersion(),
                List.of(submittedArtifact(file, content)), "Answer");
        var key = UUID.randomUUID().toString();
        var accepted = admission.acceptInput(gate.getId(), command, key, flowConfigurator);
        Assertions.assertEquals(202, accepted.status());
        var queued = runRepository.findById(runId).orElseThrow();
        var pendingGate = savedGate(gate.getId());
        var attempt = nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow();
        long auditCount = auditEventRepository.countByRunId(runId);
        String scheduleStatus = schedules.findById(scheduleId).orElseThrow().getLastRunStatus();
        Assertions.assertEquals("queued", scheduleStatus);
        org.mockito.Mockito.doThrow(new OptimisticLockingFailureException("late submit conflict"))
                .when(spiedRuns).flush();
        try {
            Assertions.assertThrows(OptimisticLockingFailureException.class, () -> applyPending(runId));
            var retained = runRepository.findById(runId).orElseThrow();
            Assertions.assertEquals(RunStatus.QUEUED, retained.getStatus());
            Assertions.assertEquals(queued.getResourceVersion(), retained.getResourceVersion());
            Assertions.assertEquals("answer-questions", retained.getCurrentNodeId());
            Assertions.assertEquals(queued.getQueuedReason(), retained.getQueuedReason());
            Assertions.assertEquals(gate.getId(), pendingInputs.pendingGateId(runId).orElseThrow());
            var saved = savedGate(gate.getId());
            Assertions.assertEquals(GateStatus.AWAITING_INPUT, saved.getStatus());
            Assertions.assertEquals(pendingGate.getPayloadJson(), saved.getPayloadJson());
            Assertions.assertEquals(pendingGate.getResourceVersion(), saved.getResourceVersion());
            var retainedAttempt = nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow();
            Assertions.assertEquals(NodeExecutionStatus.WAITING_GATE, retainedAttempt.getStatus());
            Assertions.assertEquals(attempt.getResourceVersion(), retainedAttempt.getResourceVersion());
            Assertions.assertEquals(scheduleStatus, schedules.findById(scheduleId).orElseThrow().getLastRunStatus());
            Assertions.assertEquals(auditCount, auditEventRepository.countByRunId(runId));
            if (jsonForm) {
                Assertions.assertEquals(objectMapper.readTree(FORM_ANSWERS), objectMapper.readTree(Files.readString(output)));
            }
            Assertions.assertArrayEquals(content.getBytes(StandardCharsets.UTF_8),
                    pendingInputs.findFiles(runId, gate.getId(), accepted.body().commandId()).getFirst().content());
            Assertions.assertEquals(initialVersionNo, inputArtifactVersion(gate, file.path("artifact_key").asText()).getVersionNo());
            verify(hookDispatchService, never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
            Assertions.assertEquals(accepted, admission.acceptInput(gate.getId(), command, key, flowConfigurator));
        } finally {
            org.mockito.Mockito.doCallRealMethod().when(spiedRuns).flush();
        }
        Assertions.assertTrue(applyPending(runId));
        Assertions.assertEquals(GateStatus.SUBMITTED, savedGate(gate.getId()).getStatus());
        Assertions.assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        Assertions.assertTrue(pendingInputs.pendingGateId(runId).isEmpty());
        if (jsonForm) {
            Assertions.assertEquals(objectMapper.readTree(FORM_ANSWERS), objectMapper.readTree(Files.readString(output)));
        } else {
            Assertions.assertEquals(content, Files.readString(output));
        }
        var version = inputArtifactVersion(gate, file.path("artifact_key").asText());
        Assertions.assertEquals(initialVersionNo + 1, version.getVersionNo());
        Assertions.assertEquals(ChecksumUtil.sha256(Files.readAllBytes(output)), version.getChecksum());
        Assertions.assertEquals(Files.size(output), version.getSizeBytes());
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void cancelledInputDoesNotPublishDecisionOrOverwriteCancelledGate() throws Exception {
        var flow = createPublishedFlow("input-cancel-race", humanInputFlowYaml("input-cancel-race"), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Cancel input");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var key = UUID.randomUUID().toString();
        var command = inputCommand(gate, "Cancelled answer");
        var accepted = admission.acceptInput(gate.getId(), command, key, flowConfigurator);
        var queued = queue.findOwnedRun(worker.identity(), runId).orElseThrow().fence();
        stops.requestStop(runId, null, locked -> {});
        wakeOwnedRun(runId);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.CANCELLED);
        Assertions.assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        Assertions.assertEquals(GateStatus.CANCELLED, savedGate(gate.getId()).getStatus());
        Assertions.assertEquals(NodeExecutionStatus.CANCELLED,
                nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStatus());
        Assertions.assertEquals(accepted, admission.acceptInput(gate.getId(), command, key, flowConfigurator));
        verify(hookDispatchService, never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void concurrentInputSubmissionsAcceptSameVersionOnlyOnce() throws Exception {
        var flow = createPublishedFlow("input-duplicate-race", humanInputFlowYaml("input-duplicate-race"), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Concurrent input");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var accepted = new java.util.concurrent.atomic.AtomicInteger();
        var rejected = new java.util.concurrent.atomic.AtomicInteger();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks = List.of("First answer", "Second answer").stream().map(answer -> pool.submit(() -> {
                try {
                    Assertions.assertTrue(start.await(10, TimeUnit.SECONDS));
                    Assertions.assertEquals(202, admission.acceptInput(gate.getId(), inputCommand(gate, answer), UUID.randomUUID().toString(), flowConfigurator).status());
                    accepted.incrementAndGet();
                } catch (ConflictException expected) { rejected.incrementAndGet(); }
                return null;
            })).toList();
            start.countDown();
            for (var task : tasks) task.get(20, TimeUnit.SECONDS);
        }
        Assertions.assertEquals(1, accepted.get());
        Assertions.assertEquals(1, rejected.get());
        Assertions.assertEquals(1, objectMapper.readTree(savedGate(gate.getId()).getPayloadJson()).path("worker_commands").size());
        Assertions.assertTrue(applyPending(runId));
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> "gate_input_submitted".equals(event.getEventType())).count());
    }

    private UUID createRunAndWake(String token, UUID projectId, String flowName, String request) throws Exception {
        return createRunAndWake(token, projectId, flowName, request, "isolated_attempt_sessions");
    }

    private UUID createRunAndWake(String token, UUID projectId, String flowName, String request, String mode) throws Exception {
        UUID runId = createRunViaApi(token, projectId, flowName, request, mode);
        wakeOwnedRun(runId);
        return runId;
    }

    private GateInstanceEntity savedGate(UUID gateId) { return gateInstanceRepository.findById(gateId).orElseThrow(); }

    private boolean applyPending(UUID runId) {
        Outcome outcome = steps.processOwnedTickStep(queue.findOwnedRun(worker.identity(), runId).orElseThrow().fence());
        return outcome == Outcome.ADVANCED || outcome == Outcome.PAUSED;
    }

    private GateInstanceEntity approveAndApply(UUID gateId, ApproveGateCommand command, User actor) {
        var response = admission.acceptApproval(gateId, command, UUID.randomUUID().toString(), actor);
        Assertions.assertEquals(202, response.status());
        Assertions.assertTrue(applyPending(response.body().runId()));
        return savedGate(gateId);
    }

    private GateInstanceEntity reworkAndApply(UUID gateId, ReworkGateCommand command, User actor) {
        var response = admission.acceptRework(gateId, savedGate(gateId).getGateKind(), command, UUID.randomUUID().toString(), actor);
        Assertions.assertEquals(202, response.status());
        Assertions.assertTrue(applyPending(response.body().runId()));
        return savedGate(gateId);
    }

    private GateInstanceEntity submitAndApply(UUID gateId, SubmitInputCommand command, User actor) {
        var response = admission.acceptInput(gateId, command, UUID.randomUUID().toString(), actor);
        Assertions.assertEquals(202, response.status());
        Assertions.assertTrue(applyPending(response.body().runId()));
        return savedGate(gateId);
    }

    private User reviewer() {
        return User.builder().id(UUID.randomUUID()).username("qa-reviewer").enabled(true)
                .teamId(project.getTeamId()).teamRole(TeamRole.QA).build();
    }

    private SubmitInputCommand inputCommand(GateInstanceEntity gate, String answer) {
        return new SubmitInputCommand(gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64(answer))), answer);
    }

    private JsonNode inputSnapshot(GateInstanceEntity gate, String path) throws Exception {
        JsonNode payload = objectMapper.readTree(gate.getPayloadJson());
        for (JsonNode artifact : payload.path("human_input_artifacts")) {
            if (path.equals(artifact.path("path").asText())) {
                return artifact;
            }
        }
        throw new AssertionError("Missing input artifact: " + path);
    }

    private SubmittedArtifact submittedArtifact(JsonNode artifact, String content) {
        return new SubmittedArtifact(artifact.path("artifact_key").asText(), artifact.path("path").asText(),
                artifact.path("scope").asText(), encodeBase64(content));
    }

    private ArtifactVersionEntity inputArtifactVersion(GateInstanceEntity gate, String artifactKey) {
        return artifactVersions.findByRunIdAndNodeIdAndArtifactKeyAndIdentityKey(gate.getRunId(), gate.getNodeId(),
                artifactKey, gate.getNodeExecutionId().toString()).orElseThrow();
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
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
                () -> submitAndApply(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void approveExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow(
                "gate-approve-version",
                humanApprovalFlowYaml("gate-approve-version", "APPROVE_MISMATCH"),
                "implement-change"
        );

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(
                gate.getResourceVersion() + 1,
                "Approve",
                List.of()
        );

        Assertions.assertThrows(
                ConflictException.class,
                () -> approveAndApply(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-version",
                humanApprovalFlowYaml("gate-rework-version", "REWORK_MISMATCH"),
                "implement-change"
        );

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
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
                () -> reworkAndApply(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void submitInputRequiredArtifactMustBeModified() throws Exception {
        var flow = createPublishedFlow("gate-required-input", humanInputFlowYaml("gate-required-input"), "draft-questions");

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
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

        var accepted = admission.acceptInput(gate.getId(), command, UUID.randomUUID().toString(), flowConfigurator);
        Assertions.assertEquals(202, accepted.status());
        applyPending(runId);
        Assertions.assertEquals("INVALID", objectMapper.readTree(savedGate(gate.getId()).getPayloadJson())
                .path("worker_commands").get(0).path("status").asText());

        GateInstanceEntity updatedGate = gateInstanceRepository.findById(gate.getId())
                .orElseThrow(() -> new IllegalStateException("Gate not found after validation"));
        Assertions.assertEquals(GateStatus.FAILED_VALIDATION, updatedGate.getStatus());
        verify(hookDispatchService, never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void submitInputCompactsChangedJsonAndPreservesSourceAndOtherFormats() throws Exception {
        String name = "compact-human-form";
        var flow = createPublishedFlow(name, humanInputFormFlowYaml(name,
                Map.of("questions.json", true, "notes.md", true, "optional.json", false)), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var questions = inputSnapshot(gate, "questions.json");
        var notes = inputSnapshot(gate, "notes.md");
        var optional = inputSnapshot(gate, "optional.json");
        Path root = Path.of(run.getWorkspaceRoot());
        Path output = root.resolve(questions.path("workspace_path").asText());
        Path source = Path.of(questions.path("source_path").asText());
        Assertions.assertEquals(root.resolve(".hgsdlc/nodes/answer-questions/attempt-1/questions.json"), output);
        Assertions.assertEquals(ORIGINAL_FORM, questions.path("content").asText());
        Assertions.assertEquals(ORIGINAL_FORM, Files.readString(source));
        Assertions.assertEquals(ORIGINAL_FORM, Files.readString(output));
        Assertions.assertEquals(ChecksumUtil.sha256(ORIGINAL_FORM), questions.path("expected_previous_sha").asText());

        var closed = submitAndApply(gate.getId(), new SubmitInputCommand(gate.getResourceVersion(), List.of(
                submittedArtifact(questions, FILLED_FORM), submittedArtifact(notes, FILLED_FORM),
                submittedArtifact(optional, ORIGINAL_FORM)), "Answers"), flowConfigurator);

        Assertions.assertEquals(GateStatus.SUBMITTED, closed.getStatus());
        byte[] result = Files.readAllBytes(output);
        Assertions.assertEquals(objectMapper.readTree(FORM_ANSWERS), objectMapper.readTree(result));
        Assertions.assertArrayEquals(ORIGINAL_FORM.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(source));
        Assertions.assertArrayEquals("checkout copy".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(root.resolve("main/questions.json")));
        Assertions.assertArrayEquals(FILLED_FORM.getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(root.resolve(notes.path("workspace_path").asText())));
        Assertions.assertArrayEquals(ORIGINAL_FORM.getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(root.resolve(optional.path("workspace_path").asText())));

        var version = inputArtifactVersion(gate, "questions");
        Assertions.assertEquals(gate.getNodeExecutionId(), version.getNodeExecutionId());
        Assertions.assertEquals(ArtifactScope.RUN, version.getScope());
        Assertions.assertEquals(ArtifactKind.HUMAN_INPUT, version.getKind());
        Assertions.assertEquals(output, Path.of(version.getPath()));
        Assertions.assertEquals(ChecksumUtil.sha256(result), version.getChecksum());
        Assertions.assertEquals((long) result.length, version.getSizeBytes());
        var advanced = runRepository.findById(runId).orElseThrow();
        Path referenced = artifactPaths.resolveArtifactRefPath(advanced, gate.getNodeId(), "run", "questions.json");
        Assertions.assertEquals(output, referenced);
        Assertions.assertArrayEquals(result, Files.readAllBytes(referenced));
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"arbitrary\":true}",
            "{\"kind\":\"human-form\",\"fields\":[",
            "{\"kind\":\"human-form\",\"fields\":[{\"id\":\"question\",\"value\":true}]} {}",
            "{\"kind\":\"human-form\",\"fields\":[{\"id\":\"question\",\"value\":true,\"value\":false}]}",
            "{\"kind\":\"human-form\",\"fields\":[{\"label\":\"\",\"value\":true}]}"
    })
    void submitInputPreservesUntransformableJsonBytes(String content) throws Exception {
        String name = "untransformable-form";
        var flow = createPublishedFlow(name, humanInputFormFlowYaml(name, Map.of("questions.json", true)), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var artifact = inputSnapshot(gate, "questions.json");

        var closed = submitAndApply(gate.getId(), new SubmitInputCommand(gate.getResourceVersion(),
                List.of(submittedArtifact(artifact, content)), "Submitted JSON"), flowConfigurator);

        Assertions.assertEquals(GateStatus.SUBMITTED, closed.getStatus());
        Path output = Path.of(run.getWorkspaceRoot()).resolve(artifact.path("workspace_path").asText());
        Assertions.assertArrayEquals(content.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(output));
        Assertions.assertEquals(ChecksumUtil.sha256(content), inputArtifactVersion(gate, "questions").getChecksum());
    }

    @Test
    void rejectedInputRestoresAllFormsBeforeNewSubmission() throws Exception {
        String name = "restore-human-forms";
        var flow = createPublishedFlow(name, humanInputFormFlowYaml(name,
                Map.of("questions.json", true, "second.json", true)), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        var questions = inputSnapshot(gate, "questions.json");
        var second = inputSnapshot(gate, "second.json");

        var rejected = submitAndApply(gate.getId(), new SubmitInputCommand(gate.getResourceVersion(), List.of(
                submittedArtifact(questions, FILLED_FORM), submittedArtifact(second, ORIGINAL_FORM)),
                "First submission"), flowConfigurator);

        Assertions.assertEquals(GateStatus.FAILED_VALIDATION, rejected.getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        var commands = objectMapper.readTree(rejected.getPayloadJson()).path("worker_commands");
        Assertions.assertEquals(1, commands.size());
        Assertions.assertEquals("INVALID", commands.get(0).path("status").asText());
        Assertions.assertFalse(commands.get(0).path("errors").isEmpty());
        Assertions.assertTrue(pendingInputs.pendingGateId(runId).isEmpty());
        for (String path : List.of("questions.json", "second.json")) {
            JsonNode artifact = inputSnapshot(rejected, path);
            Path output = Path.of(run.getWorkspaceRoot()).resolve(artifact.path("workspace_path").asText());
            Assertions.assertArrayEquals(ORIGINAL_FORM.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(output));
            Assertions.assertArrayEquals(ORIGINAL_FORM.getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(Path.of(artifact.path("source_path").asText())));
            Assertions.assertEquals(ORIGINAL_FORM, artifact.path("content").asText());
            Assertions.assertEquals(ChecksumUtil.sha256(ORIGINAL_FORM), artifact.path("expected_previous_sha").asText());
        }
        verify(hookDispatchService, never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));

        var closed = submitAndApply(gate.getId(), new SubmitInputCommand(rejected.getResourceVersion(), List.of(
                submittedArtifact(inputSnapshot(rejected, "questions.json"), FILLED_FORM),
                submittedArtifact(inputSnapshot(rejected, "second.json"), FILLED_FORM)),
                "Corrected submission"), flowConfigurator);
        Assertions.assertEquals(GateStatus.SUBMITTED, closed.getStatus());
        var history = objectMapper.readTree(closed.getPayloadJson()).path("worker_commands");
        Assertions.assertEquals(2, history.size());
        Assertions.assertEquals("INVALID", history.get(0).path("status").asText());
        Assertions.assertEquals("APPLIED", history.get(1).path("status").asText());
        for (String path : List.of("questions.json", "second.json")) {
            Path output = Path.of(run.getWorkspaceRoot()).resolve(inputSnapshot(rejected, path).path("workspace_path").asText());
            Assertions.assertEquals(objectMapper.readTree(FORM_ANSWERS), objectMapper.readTree(Files.readString(output)));
        }
        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectedInputResubmissionStartsFreshTick(boolean fileConflict) throws Exception {
        String flowName = "gate-resubmission-" + fileConflict;
        var flow = createPublishedFlow(flowName, humanInputFlowYaml(flowName), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path input = Path.of(run.getWorkspaceRoot(), ".hgsdlc", "nodes", gate.getNodeId(), "attempt-1", "questions.md");
        String original = Files.readString(input, StandardCharsets.UTF_8);
        Assertions.assertEquals(202, admission.acceptInput(gate.getId(), inputCommand(gate, original),
                UUID.randomUUID().toString(), flowConfigurator).status());
        if (fileConflict) {
            Files.writeString(input, original + "\nConcurrent workspace edit\n", StandardCharsets.UTF_8);
        }

        var pool = new ArrayDeque<Runnable>();
        var scanner = new ArrayDeque<Runnable>();
        var cleanupCount = new AtomicInteger();
        var gateInvocations = new AtomicInteger();
        var firstFence = queue.findDispatchable(worker.identity(), runId).orElseThrow().fence();
        try (var competing = Executors.newSingleThreadExecutor()) {
            var dispatcher = new OwnedRunDispatcher(worker.identity(), queue, () -> true, pool::add, current -> {
                if (!current.fence().nodeId().equals(gate.getNodeId())) {
                    return steps.processOwnedTickStep(current.fence());
                }
                if (gateInvocations.incrementAndGet() == 2) {
                    Assertions.assertEquals(1, cleanupCount.get(), "resubmission must start after the previous task closes");
                    Outcome outcome = steps.processOwnedTickStep(current.fence());
                    Assertions.assertEquals(Outcome.ADVANCED, outcome);
                    return outcome;
                }
                Outcome outcome = steps.processOwnedTickStep(current.fence());
                Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
                var reopened = savedGate(gate.getId());
                Assertions.assertEquals(fileConflict ? GateStatus.AWAITING_INPUT : GateStatus.FAILED_VALIDATION, reopened.getStatus());
                try {
                    Assertions.assertEquals(fileConflict ? "CONFLICT" : "INVALID",
                            objectMapper.readTree(reopened.getPayloadJson()).path("worker_commands").get(0).path("status").asText());
                    Assertions.assertEquals(original, Files.readString(input, StandardCharsets.UTF_8));
                    String updated = original + "\nQ2: answer\n";
                    // Commit the new submission before the dispatcher reads the next RunWork.
                    var accepted = competing.submit(() -> admission.acceptInput(reopened.getId(),
                            inputCommand(reopened, updated), UUID.randomUUID().toString(), flowConfigurator)).get(10, TimeUnit.SECONDS);
                    Assertions.assertEquals(202, accepted.status());
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
                var next = queue.findDispatchable(worker.identity(), runId).orElseThrow().fence();
                Assertions.assertNotEquals(firstFence.resourceVersion(), next.resourceVersion());
                Assertions.assertEquals(firstFence.attemptId(), next.attemptId());
                Assertions.assertEquals(Outcome.PAUSED, outcome);
                return outcome;
            }, ignored -> {}, new RunActivityRegistry(), (previous, next) -> steps.canContinueOwnedTick(next),
                    () -> cleanupCount::incrementAndGet, scanner::add, () -> 1);

            dispatcher.wake(runId);
            scanner.removeFirst().run();
            pool.removeFirst().run();
            Assertions.assertEquals(1, gateInvocations.get());
            Assertions.assertEquals(1, cleanupCount.get());
            Assertions.assertEquals(RunStatus.QUEUED, runRepository.findById(runId).orElseThrow().getStatus());

            scanner.removeFirst().run();
            pool.removeFirst().run();
            Assertions.assertEquals(2, gateInvocations.get());
            Assertions.assertEquals(2, cleanupCount.get());
            Assertions.assertEquals(GateStatus.SUBMITTED, savedGate(gate.getId()).getStatus());
        }
    }

    @Test
    void reservedReworkRecoversItsOriginalFilePolicyAndInstruction() throws Exception {
        var gate = newReviewGate("frozen-rework-policy");
        var run = runRepository.findById(gate.getRunId()).orElseThrow();
        Path untracked = Path.of(run.getWorkspaceRoot(), "main", "unaccepted.txt");
        Files.writeString(untracked, "must be discarded");
        String key = UUID.randomUUID().toString();
        var command = new ReworkGateCommand(gate.getResourceVersion(), null, "Original instruction", false, "new_session", List.of());
        var accepted = admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key, flowConfigurator);
        Assertions.assertEquals(202, accepted.status());
        Assertions.assertTrue(Files.exists(untracked));
        // Explicit persisted test data: a late discussion row must not replace the command's frozen text or file policy.
        persistInline(gate, null, "Unaccepted discussion edit", 1);
        Assertions.assertTrue(applyPending(run.getId()));
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, savedGate(gate.getId()).getStatus());
        Assertions.assertFalse(Files.exists(untracked), "Discard policy must come from the accepted command");
        var summary = objectMapper.readTree(nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStepSummaryJson());
        Assertions.assertEquals("Original instruction", summary.path("rework_instruction").asText());
        Assertions.assertEquals(accepted, admission.acceptRework(gate.getId(), GateKind.HUMAN_APPROVAL, command, key, flowConfigurator));
    }

    @Test
    void requestReworkDiscardResetsWorkspaceToCheckpoint() throws Exception {
        String marker = "DISCARD_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-rework-discard",
                humanApprovalFlowYaml("gate-rework-discard", marker),
                "implement-change"
        );

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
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
        reworkAndApply(gate.getId(), command, flowConfigurator);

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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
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
                () -> reworkAndApply(gate.getId(), command, flowConfigurator)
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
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
        reworkAndApply(gate.getId(), command, flowConfigurator);

        verify(hookDispatchService, times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
        Assertions.assertEquals(List.of("QUEUED", "REWORK_REQUESTED", "implement-change"), observed);

        String afterRework = Files.readString(readmePath, StandardCharsets.UTF_8);
        Assertions.assertTrue(afterRework.contains(marker), "Keep rework must preserve workspace changes");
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Checkpoint invalidate");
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


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void inputDiscussionFirstCommitsRootOrReplyBeforeSubmitClosesGate(boolean reply) throws Exception {
        var fixture = artifactInputGate("input-discussion-before-submit-" + reply);
        var gate = fixture.gate();
        var root = reply ? discussions.create(gate.getId(), fixture.comment(), flowConfigurator) : null;
        var saved = new CountDownLatch(1);
        var submitStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        org.mockito.stubbing.Answer<Object> holdSavedMessage = invocation -> {
            var result = invocation.callRealMethod();
            saved.countDown();
            Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            return result;
        };
        if (reply) doAnswer(holdSavedMessage).when(reviewComments).saveReply(any());
        else doAnswer(holdSavedMessage).when(reviewComments).save(any());
        var message = java.util.concurrent.CompletableFuture.supplyAsync(() -> reply
                ? discussions.reply(gate.getId(), root.getId(),
                        new ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand("reply before submit", UUID.randomUUID()),
                        flowConfigurator).getId()
                : discussions.create(gate.getId(), fixture.comment(), flowConfigurator).getId());
        Assertions.assertTrue(saved.await(10, TimeUnit.SECONDS));
        var submit = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            submitStarted.countDown();
            return submitAndApply(gate.getId(), inputCommand(gate, "submitted answer"), flowConfigurator);
        });
        try {
            Assertions.assertTrue(submitStarted.await(10, TimeUnit.SECONDS));
            Assertions.assertThrows(java.util.concurrent.TimeoutException.class, () -> submit.get(250, TimeUnit.MILLISECONDS));
        } finally { release.countDown(); }
        UUID acceptedId = message.get(20, TimeUnit.SECONDS);
        Assertions.assertEquals(GateStatus.SUBMITTED, submit.get(20, TimeUnit.SECONDS).getStatus());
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
        var discussionStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            ru.hgd.sdlc.domain.execution.AuditEventEntity event = invocation.getArgument(0);
            if ("gate_input_accepted".equals(event.getEventType()) && gate.getId().equals(event.getGateId())) {
                closing.countDown();
                Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            }
            return invocation.callRealMethod();
        }).when(inputAuditRows).save(any());
        var submit = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                submitAndApply(gate.getId(), inputCommand(gate, "submitted answer"), flowConfigurator));
        Assertions.assertTrue(closing.await(10, TimeUnit.SECONDS));
        var message = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            discussionStarted.countDown();
            try {
                if (reply) discussions.reply(gate.getId(), root.getId(),
                        new ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand("late reply", UUID.randomUUID()), flowConfigurator);
                else discussions.create(gate.getId(), fixture.comment(), flowConfigurator);
                return false;
            } catch (ConflictException expected) { return true; }
        });
        try {
            Assertions.assertTrue(discussionStarted.await(10, TimeUnit.SECONDS));
            Assertions.assertFalse(message.isDone(), "Discussion must wait for the input closure transaction");
        } finally { release.countDown(); }
        Assertions.assertEquals(GateStatus.SUBMITTED, submit.get(20, TimeUnit.SECONDS).getStatus());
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
        reworkAndApply(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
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
                reworkAndApply(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
                        null, "discard", false, "new_session", List.of()), flowConfigurator);
                return false;
            } catch (ValidationException expected) { return true; }
        });
        try { Assertions.assertFalse(rework.isDone()); }
        finally { release.countDown(); }
        Assertions.assertNotNull(comment.get(20, TimeUnit.SECONDS).getId());
        Assertions.assertTrue(rework.get(20, TimeUnit.SECONDS));
        verify(inputRevisitWorkspace, never()).prepareOwnedRevisit(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any());
        Assertions.assertEquals(GateStatus.AWAITING_INPUT, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
    }

    @Test
    void inputReworkFirstBlocksNewDiscussionUntilClosureThenRejectsIt() throws Exception {
        var fixture = artifactInputGate("input-rework-before-comment");
        var gate = fixture.gate();
        var preparing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            var event = invocation.<ru.hgd.sdlc.domain.execution.AuditEventEntity>getArgument(0);
            if ("gate_rework_accepted".equals(event.getEventType()) && gate.getId().equals(event.getGateId())) {
                preparing.countDown();
                Assertions.assertTrue(release.await(10, TimeUnit.SECONDS));
            }
            return invocation.callRealMethod();
        }).when(inputAuditRows).save(any());
        var rework = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                reworkAndApply(gate.getId(), new ReworkGateCommand(gate.getResourceVersion(),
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
        Assertions.assertEquals(GateStatus.REWORK_REQUESTED, rework.get(20, TimeUnit.SECONDS).getStatus());
        Assertions.assertTrue(comment.get(20, TimeUnit.SECONDS));
        Assertions.assertTrue(reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).isEmpty());
    }

    private record ArtifactInputFixture(GateInstanceEntity gate,
            ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand comment) {}

    private ArtifactInputFixture artifactInputGate(String name) throws Exception {
        var flow = createPublishedFlow(name, humanInputReworkFlowYaml(name, "INPUT_ARTIFACT_MARKER"), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Artifact feedback");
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
        String signature = discussions.confirmContext(gate.getId(), command, flowConfigurator);
        return new ArtifactInputFixture(savedGate(gate.getId()), new ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand(
                command.expectedSlotVersion(), command.reviewerRole(), command.repositoryAlias(), command.filePath(),
                command.diffSide(), command.baseSha(), command.headSha(), command.range(), command.selectedText(),
                command.body(), command.clientRequestId(), command.artifactContext(), signature));
    }

    @Test
    void requestReworkForHumanInputKeepIsAllowed() throws Exception {
        String marker = "INPUT_KEEP_MARKER_" + UUID.randomUUID().toString().substring(0, 8);
        var flow = createPublishedFlow(
                "gate-input-rework-keep",
                humanInputReworkFlowYaml("gate-input-rework-keep", marker),
                "draft-questions"
        );

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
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
        reworkAndApply(gate.getId(), command, flowConfigurator);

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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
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
        reworkAndApply(gate.getId(), command, flowConfigurator);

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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Discard should ignore policy");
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
                () -> reworkAndApply(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkSharedModeRejectsNewSessionPolicy() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-shared-ignore-policy",
                humanApprovalFlowYaml("gate-rework-shared-ignore-policy", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunAndWake(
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
                () -> reworkAndApply(gate.getId(), command, flowConfigurator)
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

        UUID runId = createRunAndWake(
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

        reworkAndApply(gate.getId(), command, flowConfigurator);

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
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), initialFeatureRequest);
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

        reworkAndApply(gate.getId(), command, flowConfigurator);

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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Policy is required");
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
                () -> reworkAndApply(gate.getId(), command, flowConfigurator)
        );
    }

    @Test
    void requestReworkRequiresKeepChangesFlag() throws Exception {
        var flow = createPublishedFlow(
                "gate-rework-keep-required",
                humanApprovalFlowYaml("gate-rework-keep-required", "MARKER"),
                "implement-change"
        );

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "keep_changes is required");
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
                () -> reworkAndApply(gate.getId(), command, flowConfigurator)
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Implement and review");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        ApproveGateCommand command = new ApproveGateCommand(gate.getResourceVersion(), "Approve", List.of());
        Assertions.assertDoesNotThrow(() -> approveAndApply(gate.getId(), command, flowConfigurator));

        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondRunId = createRunAndWake(token, secondProject.getId(), flow.getCanonicalName(), "Implement and review again");
        waitForRunStatus(secondRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(secondRunId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        Assertions.assertDoesNotThrow(() -> approveAndApply(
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

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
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

        Assertions.assertDoesNotThrow(() -> submitAndApply(gate.getId(), command, flowConfigurator));

        Project secondProject = createProject(projectRepoUrl(project));
        UUID secondRunId = createRunAndWake(token, secondProject.getId(), flow.getCanonicalName(), "Collect details again");
        RunEntity secondRun = waitForRunStatus(secondRunId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity secondGate = waitForGateStatus(secondRunId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path secondQuestionsPath = Path.of(secondRun.getWorkspaceRoot())
                .resolve(".hgsdlc")
                .resolve("nodes")
                .resolve(secondGate.getNodeId())
                .resolve("attempt-1")
                .resolve("questions.md");
        String secondEditedContent = Files.readString(secondQuestionsPath, StandardCharsets.UTF_8) + "\nQ2: answer\n";
        Assertions.assertDoesNotThrow(() -> submitAndApply(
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
    void humanInputFileSaveRemainsAvailable() throws Exception {
        var name = "gate-input-file-save";
        var flow = createPublishedFlow(name, humanInputRealFileFlowYaml(name), "draft-questions");
        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Edit input file");
        var run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        Path file = Path.of(run.getWorkspaceRoot(), "main", "questions.md");
        var previous = Files.readString(file);
        var next = "input edit\n";
        codeEdits.saveFile(runId, "main/questions.md", next,
                ru.hgd.sdlc.application.execution.support.ContentHashing.sha256Hex(previous));
        Assertions.assertEquals(next, Files.readString(file));
        Assertions.assertEquals(GateStatus.AWAITING_INPUT, savedGate(gate.getId()).getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
    }

    @Test
    void submitInputWritesEditToRunScopeEvenWhenCheckoutFileExists() throws Exception {
        var flow = createPublishedFlow("gate-real-file", humanInputRealFileFlowYaml("gate-real-file"), "draft-questions");

        UUID runId = createRunAndWake(token, project.getId(), flow.getCanonicalName(), "Collect details");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);

        var artifact = inputSnapshot(gate, "questions.md");
        Path root = Path.of(run.getWorkspaceRoot());
        Path output = root.resolve(artifact.path("workspace_path").asText());
        Path source = Path.of(artifact.path("source_path").asText());
        Path realFile = root.resolve("main/questions.md");
        Assertions.assertEquals(root.resolve(".hgsdlc/nodes/answer-questions/attempt-1/questions.md"), output);
        Assertions.assertEquals("Q1?\n", Files.readString(source));
        Assertions.assertEquals("Q1?\n", Files.readString(output));
        Assertions.assertEquals("Checkout questions\n", Files.readString(realFile));

        String edited = "Q1: my answer\n";
        SubmitInputCommand command = new SubmitInputCommand(
                gate.getResourceVersion(),
                List.of(new SubmittedArtifact("questions", "questions.md", "run", encodeBase64(edited))),
                "Answered"
        );

        submitAndApply(gate.getId(), command, flowConfigurator);

        Assertions.assertEquals(edited, Files.readString(output, StandardCharsets.UTF_8));
        Assertions.assertEquals("Q1?\n", Files.readString(source));
        Assertions.assertEquals("Checkout questions\n", Files.readString(realFile));
    }

    private String humanInputRealFileFlowYaml(String flowId) {
        return humanInputFlowYaml(flowId, Map.of("questions.md", true), """
                echo 'Q1?' > .hgsdlc/nodes/draft-questions/attempt-1/questions.md
                echo 'Checkout questions' > main/questions.md
                """);
    }

    private String humanInputFormFlowYaml(String flowId, Map<String, Boolean> requiredArtifacts) {
        StringBuilder instruction = new StringBuilder();
        for (String path : requiredArtifacts.keySet()) {
            instruction.append("printf '%s' '").append(ORIGINAL_FORM)
                    .append("' > .hgsdlc/nodes/draft-questions/attempt-1/").append(path).append('\n');
            instruction.append("printf '%s' 'checkout copy' > main/").append(path).append('\n');
        }
        return humanInputFlowYaml(flowId, requiredArtifacts, instruction.toString());
    }

    private String humanInputFlowYaml(String flowId) {
        return humanInputFlowYaml(flowId, Map.of("questions.md", true), "echo \"prepare questions\"");
    }

    private String humanInputFlowYaml(String flowId, Map<String, Boolean> requiredArtifacts, String instruction) {
        StringBuilder produced = new StringBuilder();
        StringBuilder context = new StringBuilder();
        for (var artifact : requiredArtifacts.entrySet()) {
            produced.append("""
                    - scope: run
                      path: %s
                      required: true
                    """.formatted(artifact.getKey()));
            context.append("""
                    - type: artifact_ref
                      node_id: draft-questions
                      path: %s
                      scope: run
                      required: %s
                      modifiable: true
                      transfer_mode: by_ref
                    """.formatted(artifact.getKey(), artifact.getValue()));
        }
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
                %s
                    produced_artifacts:
                %s
                    expected_mutations: []
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                %s
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                %s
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
                """.formatted(flowId, flowId, instruction.indent(6).stripTrailing(),
                produced.toString().indent(6).stripTrailing(), context.toString().indent(6).stripTrailing(),
                produced.toString().indent(6).stripTrailing());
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
                .andExpect(status().isAccepted());
        UUID runId = savedGate(gateId).getRunId();
        Assertions.assertTrue(applyPending(runId));
        wakeOwnedRun(runId);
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
                .andExpect(status().isAccepted());
        UUID runId = savedGate(gateId).getRunId();
        Assertions.assertTrue(applyPending(runId));
        wakeOwnedRun(runId);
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
