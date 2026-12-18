package ru.hgd.sdlc.runtime.application;

import static ru.hgd.sdlc.runtime.support.NotificationTestDeliveries.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.HumanTakeoverTxService;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunStateTxServiceTakeoverCompletionTest extends RuntimeIntegrationTestBase {
    @Autowired
    private RunStateTxService runStateTxService;

    @Autowired
    private HumanTakeoverTxService takeoverTransactions;

    @Autowired
    private GateTxService gateTxService;

    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    @Autowired
    private ExecutionRunScheduleRepository runScheduleRepository;

    @SpyBean
    private ExecutionRunRepository spiedRunRepository;

    @MockBean
    private HookDispatchService hookDispatchService;

    @Autowired
    private ru.hgd.sdlc.application.execution.support.RunWorkflowLockService workflowLock;

    private UUID runId;
    private UUID gateId;
    private UUID nodeExecutionId;
    private UUID scheduleId;
    private Instant initialClosedAt;
    private long gateVersion;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
        org.mockito.Mockito.reset(hookDispatchService);
        stubEnqueue(hookDispatchService);
        UUID projectId = createProject("file:///unused.git").getId();
        runId = UUID.randomUUID();
        gateId = UUID.randomUUID();
        nodeExecutionId = UUID.randomUUID();
        scheduleId = UUID.randomUUID();
        Instant now = Instant.parse("2026-08-29T10:15:30Z");
        initialClosedAt = now.minusSeconds(60);

        runScheduleRepository.save(RunScheduleEntity.builder()
                .id(scheduleId)
                .projectId(projectId)
                .flowCanonicalName("takeover-atomicity")
                .targetBranch("main")
                .featureRequest("Review changes")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .debugMode(false)
                .cronExpr("0 0 * * * *")
                .timezone("UTC")
                .overlapStrategy(RunScheduleOverlapStrategy.SKIP)
                .status(RunScheduleStatus.ACTIVE)
                .queueOnePending(false)
                .lastRunId(runId)
                .lastRunStatus("human_takeover")
                .createdBy("test")
                .createdAt(now)
                .updatedAt(now)
                .build());

        runRepository.save(RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("takeover-atomicity")
                .flowSnapshotJson("{}")
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}")
                .status(RunStatus.HUMAN_TAKEOVER)
                .currentNodeId("review")
                .featureRequest("Review changes")
                .errorCode("STALE_ERROR")
                .errorMessage("must be cleared")
                .scheduleId(scheduleId)
                .createdBy("test")
                .createdAt(now)
                .build());
        nodeExecutionRepository.save(NodeExecutionEntity.builder()
                .id(nodeExecutionId)
                .runId(runId)
                .nodeId("review")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(now)
                .build());
        GateInstanceEntity gate = gateInstanceRepository.save(GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .nodeId("review")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("TEAM_MEMBER")
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\",\"takeover_mode\":\"ide\",\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"}}")
                .openedAt(now)
                .closedAt(initialClosedAt)
                .build());
        gateVersion = gate.getResourceVersion();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = GateStatus.class,
            names = {"AWAITING_ASSIGNEE_DECISION", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void takeoverReturnRestoresPersistedOriginInsteadOfCallerPayload(GateStatus origin) throws Exception {
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId).orElseThrow();
        gate.setPayloadJson(objectMapper.writeValueAsString(Map.of("takeover",
                Map.of("origin_approval_phase", origin.name()), "reviewers", java.util.List.of("QA"))));
        gate = gateInstanceRepository.save(gate);
        var result = takeoverTransactions.returnHumanTakeoverToGate(runId, gateId, nodeExecutionId,
                gate.getResourceVersion(), Map.of("takeover", Map.of("origin_approval_phase", "AWAITING_ASSIGNEE_DECISION")),
                "reviewer", Map.of());
        assertEquals(origin, result.gate().getStatus());
        assertEquals(origin, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
    }

    @Test
    void inputSubmissionRollsBackAllStateAndHookOnLateConflict() {
        var command = prepareInputSubmission();
        org.mockito.Mockito.doThrow(new OptimisticLockingFailureException("late submit conflict"))
                .when(spiedRunRepository).flush();

        assertThrows(ConflictException.class, () -> runStateTxService.submitGateInputDecision(command));

        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals("review", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertTrue(runRepository.findOldestQueuedRunIds("executor_capacity", 100).isEmpty());
        assertEquals(GateStatus.AWAITING_INPUT, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.WAITING_GATE, nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus());
        assertEquals("waiting_gate", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void queuedRunCanBeClaimedOnlyOnceByConcurrentWorkers() {
        runStateTxService.submitGateInputDecision(prepareInputSubmission());
        RunEntity queued = runRepository.findById(runId).orElseThrow();
        CountDownLatch start = new CountDownLatch(1);
        java.util.function.Supplier<Boolean> claim = () -> {
            try {
                if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("Worker did not start");
            } catch (InterruptedException ex) {
                throw new RuntimeException(ex);
            }
            return runStateTxService.markRunResumed(runId, queued.getDebugContinuationEpoch(),
                    queued.getResourceVersion(), queued.getCurrentNodeId());
        };
        var first = CompletableFuture.supplyAsync(claim);
        var second = CompletableFuture.supplyAsync(claim);
        start.countDown();

        assertEquals(1, (first.orTimeout(10, TimeUnit.SECONDS).join() ? 1 : 0)
                + (second.orTimeout(10, TimeUnit.SECONDS).join() ? 1 : 0));
        RunEntity resumed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.RUNNING, resumed.getStatus());
        assertEquals(queued.getResourceVersion() + 1, resumed.getResourceVersion());
        assertNull(resumed.getQueuedAt());
        assertNull(resumed.getQueuedReason());
        assertEquals("running", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
        assertEquals(1, auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> AuditEvent.RUN_RESUMED.equals(event.getEventType())).count());
    }

    @Test
    void failedQueuedClaimRollsBackStateAndCanRetry() {
        runStateTxService.submitGateInputDecision(prepareInputSubmission());
        RunEntity queued = runRepository.findById(runId).orElseThrow();
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("failed claim persistence");
        }).when(spiedRunRepository).save(org.mockito.ArgumentMatchers.any());

        assertThrows(IllegalStateException.class, () -> runStateTxService.markRunResumed(runId,
                queued.getDebugContinuationEpoch(), queued.getResourceVersion(), queued.getCurrentNodeId()));

        RunEntity retained = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, retained.getStatus());
        assertEquals(queued.getResourceVersion(), retained.getResourceVersion());
        assertEquals(queued.getQueuedAt(), retained.getQueuedAt());
        assertEquals("executor_capacity", retained.getQueuedReason());
        assertEquals("queued", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
        assertTrue(auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .noneMatch(event -> AuditEvent.RUN_RESUMED.equals(event.getEventType())));
        org.mockito.Mockito.doCallRealMethod().when(spiedRunRepository).save(org.mockito.ArgumentMatchers.any());
        assertTrue(runStateTxService.markRunResumed(runId, queued.getDebugContinuationEpoch(),
                queued.getResourceVersion(), queued.getCurrentNodeId()));
    }

    @Test
    void inputSubmissionRejectsReplayedVersionAndSendsOneCommittedDecision() {
        var command = prepareInputSubmission();
        AtomicReference<String> observed = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            observed.set(jdbcTemplate.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId));
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.GATE_DECIDED));

        runStateTxService.submitGateInputDecision(command);
        assertThrows(ConflictException.class, () -> runStateTxService.submitGateInputDecision(command));

        assertEquals("QUEUED", observed.get());
        assertEquals(GateStatus.SUBMITTED, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals("next", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.times(1)).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void inputSubmissionCannotOverwriteConcurrentCancellation() {
        var command = prepareInputSubmission();
        runStateTxService.cancelRun(runId, "reviewer");

        assertThrows(ConflictException.class, () -> runStateTxService.submitGateInputDecision(command));

        assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(GateStatus.CANCELLED, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.CANCELLED, nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus());
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.never()).deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    private RunStateTxService.GateInputTransitionCommand prepareInputSubmission() {
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setStatus(RunStatus.WAITING_GATE);
        run = runRepository.save(run);
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId).orElseThrow();
        gate.setGateKind(GateKind.HUMAN_INPUT);
        gate.setStatus(GateStatus.AWAITING_INPUT);
        gate.setClosedAt(null);
        gate = gateInstanceRepository.save(gate);
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        execution.setNodeKind("human_input");
        execution = nodeExecutionRepository.save(execution);
        RunScheduleEntity schedule = runScheduleRepository.findById(scheduleId).orElseThrow();
        schedule.setLastRunStatus("waiting_gate");
        runScheduleRepository.save(schedule);
        return new RunStateTxService.GateInputTransitionCommand(runId, gateId, nodeExecutionId, "review",
                gate.getResourceVersion(), gate.getStatus(), run.getResourceVersion(), execution.getResourceVersion(),
                "reviewer", "Answer", "{}", "next");
    }

    @Test
    void startHumanTakeoverRollsBackGateWhenRunPersistenceFailsAndRetrySucceeds() throws Exception {
        String previousPayload = prepareStartState();
        long expectedVersion = gateVersion;
        Map<String, Object> takeoverPayload = Map.of(
                "review_base_head_sha", "accepted-a",
                "takeover_session_id", UUID.randomUUID().toString(),
                "takeover_mode", "ide"
        );
        HumanTakeoverTxService.HumanTakeoverStartCommand command = startCommand(expectedVersion, takeoverPayload);

        org.mockito.Mockito.doThrow(new RuntimeException("simulated run persistence failure"))
                .doCallRealMethod()
                .when(spiedRunRepository).save(org.mockito.ArgumentMatchers.argThat(
                        candidate -> runId.equals(candidate.getId())
                                && candidate.getStatus() == RunStatus.HUMAN_TAKEOVER
                ));

        assertThrows(RuntimeException.class, () -> takeoverTransactions.startHumanTakeover(command));

        RunEntity runAfterFailure = runRepository.findById(runId).orElseThrow();
        GateInstanceEntity gateAfterFailure = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(RunStatus.WAITING_GATE, runAfterFailure.getStatus());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateAfterFailure.getStatus());
        assertEquals(expectedVersion, gateAfterFailure.getResourceVersion());
        assertEquals(previousPayload, gateAfterFailure.getPayloadJson());
        assertEquals("waiting_gate", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());

        GateActionResult retried = takeoverTransactions.startHumanTakeover(command);

        assertEquals(RunStatus.HUMAN_TAKEOVER, retried.run().getStatus());
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, retried.gate().getStatus());
        assertEquals(RunStatus.HUMAN_TAKEOVER, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, persistedGate.getStatus());
        assertEquals(
                takeoverPayload.get("takeover_session_id"),
                objectMapper.readTree(persistedGate.getPayloadJson()).path("takeover_session_id").asText()
        );
        assertEquals(1L, nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getResourceVersion());
        assertEquals("human_takeover", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
    }

    @Test
    void startHumanTakeoverNormalizesOptimisticConflictAndRollsBackAggregate() {
        String previousPayload = prepareStartState();
        long expectedVersion = gateVersion;
        HumanTakeoverTxService.HumanTakeoverStartCommand command = startCommand(
                expectedVersion,
                Map.of("takeover_session_id", UUID.randomUUID().toString())
        );
        org.mockito.Mockito.doThrow(new OptimisticLockingFailureException("simulated optimistic conflict") {})
                .when(spiedRunRepository).flush();

        ConflictException conflict = assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.startHumanTakeover(command)
        );

        assertEquals("Human takeover start conflicted with another update", conflict.getMessage());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertEquals(expectedVersion, persistedGate.getResourceVersion());
        assertEquals(previousPayload, persistedGate.getPayloadJson());
        assertEquals("waiting_gate", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
    }

    @Test
    void startHumanTakeoverRejectsStaleGateVersionWithoutWrites() {
        String previousPayload = prepareStartState();
        long expectedVersion = gateVersion;

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.startHumanTakeover(startCommand(
                        expectedVersion + 1,
                        Map.of("takeover_session_id", UUID.randomUUID().toString())
                ))
        );

        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertEquals(expectedVersion, persistedGate.getResourceVersion());
        assertEquals(previousPayload, persistedGate.getPayloadJson());
    }

    @Test
    void startHumanTakeoverRejectsGateNodeMismatchWithoutWrites() {
        String previousPayload = prepareStartState();
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId).orElseThrow();
        gate.setNodeId("different-review");
        gate = gateInstanceRepository.save(gate);
        runRepository.flush();
        long expectedVersion = gate.getResourceVersion();

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.startHumanTakeover(startCommand(
                        expectedVersion,
                        Map.of("takeover_session_id", UUID.randomUUID().toString())
                ))
        );

        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertEquals(expectedVersion, persistedGate.getResourceVersion());
        assertEquals(previousPayload, persistedGate.getPayloadJson());
    }

    @Test
    void startHumanTakeoverRejectsRunCurrentNodeMismatchWithoutWrites() {
        String previousPayload = prepareStartState();
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setCurrentNodeId("different-review");
        runRepository.save(run);
        runRepository.flush();

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.startHumanTakeover(startCommand(
                        gateVersion,
                        Map.of("takeover_session_id", UUID.randomUUID().toString())
                ))
        );

        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertEquals(previousPayload, persistedGate.getPayloadJson());
    }

    @Test
    void startHumanTakeoverRejectsNonApprovalExecutionWithoutWrites() {
        String previousPayload = prepareStartState();
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        execution.setNodeKind("process");
        nodeExecutionRepository.save(execution);
        runRepository.flush();

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.startHumanTakeover(startCommand(
                        gateVersion,
                        Map.of("takeover_session_id", UUID.randomUUID().toString())
                ))
        );

        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertEquals(previousPayload, persistedGate.getPayloadJson());
    }

    @Test
    void concurrentNodeTransitionCannotCommitAcrossHumanTakeoverStart() throws Exception {
        String previousPayload = prepareStartState();
        CountDownLatch aggregateLoadedNode = new CountDownLatch(1);
        CountDownLatch releaseAggregate = new CountDownLatch(1);
        Map<String, Object> takeoverPayload = Map.of(
                "takeover_session_id", UUID.randomUUID().toString(),
                "coordination", new BlockingJsonValue(aggregateLoadedNode, releaseAggregate)
        );

        CompletableFuture<GateActionResult> start = CompletableFuture.supplyAsync(
                () -> takeoverTransactions.startHumanTakeover(startCommand(gateVersion, takeoverPayload))
        );
        assertTrue(aggregateLoadedNode.await(5, TimeUnit.SECONDS));

        NodeExecutionEntity concurrentExecution = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        concurrentExecution.setStatus(NodeExecutionStatus.RUNNING);
        nodeExecutionRepository.save(concurrentExecution);
        releaseAggregate.countDown();

        CompletionException conflict = assertThrows(CompletionException.class, start::join);
        assertInstanceOf(ConflictException.class, conflict.getCause());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertEquals(previousPayload, persistedGate.getPayloadJson());
        assertEquals(
                NodeExecutionStatus.RUNNING,
                nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus()
        );
    }

    @Test
    void ordinaryApprovalRejectsChangedNodeVersionBeforeAggregateWrites() {
        prepareStartState();
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();

        assertThrows(
                ConflictException.class,
                () -> runStateTxService.approveGateDecision(ordinaryApprovalCommand(
                        execution.getResourceVersion() + 1
                ))
        );

        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.WAITING_GATE,
                nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void ordinaryApprovalNormalizesOptimisticConflictAndRollsBackAggregate() {
        prepareStartState();
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        org.mockito.Mockito.doThrow(new OptimisticLockingFailureException("simulated ordinary approval conflict") {})
                .when(spiedRunRepository).flush();

        ConflictException conflict = assertThrows(
                ConflictException.class,
                () -> runStateTxService.approveGateDecision(ordinaryApprovalCommand(
                        execution.getResourceVersion()
                ))
        );

        assertEquals("Gate approval conflicted with another update", conflict.getMessage());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.WAITING_GATE,
                nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
        assertEquals("waiting_gate", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
    }

    @Test
    void returnHumanTakeoverToGateCommitsRunGateAndSingleCompletionAuditAtomically() throws Exception {
        AtomicReference<String> observed = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            observed.set(jdbcTemplate.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId));
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.GATE_WAITING));
        Map<String, Object> completedPayload = Map.of(
                "takeover_mode", "ide",
                "takeover_completion_mode", "return_to_gate"
        );
        Map<String, Object> auditPayload = Map.of("comment", "Review again");

        GateActionResult result = takeoverTransactions.returnHumanTakeoverToGate(
                runId,
                gateId,
                nodeExecutionId,
                gateVersion,
                completedPayload,
                "reviewer",
                auditPayload
        );

        assertEquals("WAITING_GATE", observed.get());
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.times(1))
                .deliver(ids(runId, WebhookEvent.GATE_WAITING));
        RunEntity persistedRun = runRepository.findById(runId).orElseThrow();
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        NodeExecutionEntity persistedNode = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        RunScheduleEntity persistedSchedule = runScheduleRepository.findById(scheduleId).orElseThrow();
        var completionEvents = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> AuditEvent.HUMAN_TAKEOVER_COMPLETED.equals(event.getEventType()))
                .toList();

        assertEquals(RunStatus.WAITING_GATE, result.run().getStatus());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, result.gate().getStatus());
        assertEquals(1L, result.gate().getResourceVersion());
        assertEquals(1L, result.run().getResourceVersion());
        assertEquals(RunStatus.WAITING_GATE, persistedRun.getStatus());
        assertNull(persistedRun.getErrorCode());
        assertNull(persistedRun.getErrorMessage());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persistedGate.getStatus());
        assertNull(persistedGate.getClosedAt());
        assertEquals(
                "return_to_gate",
                objectMapper.readTree(persistedGate.getPayloadJson()).path("takeover_completion_mode").asText()
        );
        assertEquals(NodeExecutionStatus.WAITING_GATE, persistedNode.getStatus());
        assertEquals(0L, persistedNode.getResourceVersion());
        assertEquals("waiting_gate", persistedSchedule.getLastRunStatus());
        assertEquals(0L, persistedSchedule.getResourceVersion());
        assertEquals(1, completionEvents.size());
        assertEquals(ActorType.HUMAN, completionEvents.getFirst().getActorType());
        assertEquals("reviewer", completionEvents.getFirst().getActorId());
        assertEquals(
                "Review again",
                objectMapper.readTree(completionEvents.getFirst().getPayloadJson()).path("comment").asText()
        );
    }

    @Test
    void returnedGateWebhookAllowsActionBeforeAcknowledgement() {
        AtomicReference<String> observed = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            observed.set(CompletableFuture.supplyAsync(() -> workflowLock.withLock(runId, () ->
                    jdbcTemplate.queryForObject("SELECT status FROM runs WHERE id = ?", String.class, runId)))
                    .get(2, TimeUnit.SECONDS));
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.GATE_WAITING));

        workflowLock.withLock(runId, () -> takeoverTransactions.returnHumanTakeoverToGate(
                runId, gateId, nodeExecutionId, gateVersion,
                Map.of("takeover_completion_mode", "return_to_gate"), "reviewer", Map.of()));

        assertEquals("WAITING_GATE", observed.get());
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.times(1))
                .deliver(ids(runId, WebhookEvent.GATE_WAITING));
    }

    @Test
    void returnHumanTakeoverToGateRollsBackEverythingWhenGateVersionIsStale() {
        long auditCountBefore = auditEventRepository.countByRunId(runId);

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.returnHumanTakeoverToGate(
                        runId,
                        gateId,
                        nodeExecutionId,
                        gateVersion + 1,
                        Map.of("takeover_completion_mode", "return_to_gate"),
                        "reviewer",
                        Map.of("comment", "Review again")
                )
        );

        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.never())
                .deliver(ids(runId, WebhookEvent.GATE_WAITING));
        RunEntity persistedRun = runRepository.findById(runId).orElseThrow();
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        NodeExecutionEntity persistedNode = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        RunScheduleEntity persistedSchedule = runScheduleRepository.findById(scheduleId).orElseThrow();

        assertEquals(RunStatus.HUMAN_TAKEOVER, persistedRun.getStatus());
        assertEquals("STALE_ERROR", persistedRun.getErrorCode());
        assertEquals("must be cleared", persistedRun.getErrorMessage());
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, persistedGate.getStatus());
        assertEquals("{\"human_approval_contract\":\"role_review_v1\",\"takeover_mode\":\"ide\",\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"}}", persistedGate.getPayloadJson());
        assertEquals(initialClosedAt, persistedGate.getClosedAt());
        assertEquals(NodeExecutionStatus.WAITING_GATE, persistedNode.getStatus());
        assertEquals(0L, persistedNode.getResourceVersion());
        assertEquals("human_takeover", persistedSchedule.getLastRunStatus());
        assertEquals(0L, persistedSchedule.getResourceVersion());
        assertEquals(auditCountBefore, auditEventRepository.countByRunId(runId));
    }

    @Test
    void approveHumanTakeoverCommitsGateNodeRunTransitionScheduleAndAuditsTogether() throws Exception {
        AtomicReference<String> statusObservedByWebhook = new AtomicReference<>();
        AtomicReference<String> gateStatusObservedByWebhook = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            statusObservedByWebhook.set(jdbcTemplate.queryForObject(
                    "SELECT status FROM runs WHERE id = ?",
                    String.class,
                    runId
            ));
            gateStatusObservedByWebhook.set(jdbcTemplate.queryForObject(
                    "SELECT status FROM gate_instances WHERE id = ?",
                    String.class,
                    gateId
            ));
            return null;
        }).when(hookDispatchService).deliver(ids(runId, WebhookEvent.GATE_DECIDED));

        GateActionResult result = takeoverTransactions.approveHumanTakeover(
                new HumanTakeoverTxService.HumanTakeoverApprovalCommand(
                        runId,
                        gateId,
                        nodeExecutionId,
                        gateVersion,
                        Map.of("takeover_completion_mode", "approve_and_continue"),
                        "reviewer",
                        Map.of("comment", "Approved", "reviewed_artifact_version_ids", java.util.List.of()),
                        Map.of("commit_sha", "abc123", "repositories", java.util.List.of()),
                        Map.of("comment", "Approved"),
                        "{\"result\":\"approved\"}",
                        "next-step"
                )
        );

        RunEntity persistedRun = runRepository.findById(runId).orElseThrow();
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        NodeExecutionEntity persistedNode = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        RunScheduleEntity persistedSchedule = runScheduleRepository.findById(scheduleId).orElseThrow();
        var events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId);

        assertEquals(GateStatus.APPROVED, result.gate().getStatus());
        assertEquals(RunStatus.QUEUED, result.run().getStatus());
        assertEquals(GateStatus.APPROVED, persistedGate.getStatus());
        assertNotNull(persistedGate.getClosedAt());
        assertEquals(1L, persistedGate.getResourceVersion());
        assertEquals(NodeExecutionStatus.SUCCEEDED, persistedNode.getStatus());
        assertNotNull(persistedNode.getFinishedAt());
        assertEquals("{\"result\":\"approved\"}", persistedNode.getStepSummaryJson());
        assertEquals(1L, persistedNode.getResourceVersion());
        assertEquals(RunStatus.QUEUED, persistedRun.getStatus());
        assertEquals("next-step", persistedRun.getCurrentNodeId());
        assertEquals("executor_capacity", persistedRun.getQueuedReason());
        assertNotNull(persistedRun.getQueuedAt());
        assertNull(persistedRun.getErrorCode());
        assertNull(persistedRun.getErrorMessage());
        assertEquals(1L, persistedRun.getResourceVersion());
        assertEquals("queued", persistedSchedule.getLastRunStatus());
        assertEquals(0L, persistedSchedule.getResourceVersion());
        assertEquals(
                java.util.List.of(
                        "gate_approve_commit_created",
                        AuditEvent.GATE_APPROVED,
                        "node_execution_succeeded",
                        AuditEvent.RUN_QUEUED,
                        "transition_applied",
                        AuditEvent.HUMAN_TAKEOVER_COMPLETED
                ),
                events.stream().map(event -> event.getEventType()).toList()
        );
        assertEquals(
                1L,
                events.stream()
                        .filter(event -> AuditEvent.HUMAN_TAKEOVER_COMPLETED.equals(event.getEventType()))
                        .count()
        );
        assertEquals(
                "next-step",
                objectMapper.readTree(events.get(4).getPayloadJson()).path("target_node_id").asText()
        );
        assertEquals(nodeExecutionId, events.get(2).getNodeExecutionId());
        assertNull(events.get(2).getGateId());
        assertNull(events.get(4).getNodeExecutionId());
        assertEquals(gateId, events.get(4).getGateId());
        assertEquals("QUEUED", statusObservedByWebhook.get());
        assertEquals("APPROVED", gateStatusObservedByWebhook.get());
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.times(1))
                .deliver(ids(runId, WebhookEvent.GATE_DECIDED));
    }

    @Test
    void concurrentApprovalCannotOverwriteSuccessfulReturnToReview() throws Exception {
        CountDownLatch approvalLoadedGate = new CountDownLatch(1);
        CountDownLatch releaseApproval = new CountDownLatch(1);
        Map<String, Object> blockedApprovalPayload = Map.of(
                "takeover_completion_mode", "approve_and_continue",
                "coordination", new BlockingJsonValue(approvalLoadedGate, releaseApproval)
        );

        CompletableFuture<GateActionResult> approval = CompletableFuture.supplyAsync(
                () -> takeoverTransactions.approveHumanTakeover(approvalCommand("reviewer", blockedApprovalPayload))
        );
        assertTrue(approvalLoadedGate.await(5, TimeUnit.SECONDS));

        GateActionResult returned = takeoverTransactions.returnHumanTakeoverToGate(
                runId,
                gateId,
                nodeExecutionId,
                gateVersion,
                Map.of("takeover_completion_mode", "return_to_gate"),
                "reviewer",
                Map.of("comment", "Review again")
        );
        releaseApproval.countDown();

        CompletionException loser = assertThrows(CompletionException.class, approval::join);
        assertInstanceOf(ConflictException.class, loser.getCause());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, returned.gate().getStatus());
        assertEquals(RunStatus.WAITING_GATE, returned.run().getStatus());
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.WAITING_GATE, nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus());
        assertEquals("waiting_gate", runScheduleRepository.findById(scheduleId).orElseThrow().getLastRunStatus());
        assertEquals(
                1L,
                auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                        .filter(event -> AuditEvent.HUMAN_TAKEOVER_COMPLETED.equals(event.getEventType()))
                        .count()
        );
    }

    @Test
    void approvalLatePersistenceFailureRollsBackGateNodeRunTransitionScheduleAndAudits() {
        long auditCountBefore = auditEventRepository.countByRunId(runId);

        assertThrows(
                RuntimeException.class,
                () -> takeoverTransactions.approveHumanTakeover(
                        approvalCommand("x".repeat(129), Map.of("takeover_completion_mode", "approve_and_continue"))
                )
        );

        RunEntity persistedRun = runRepository.findById(runId).orElseThrow();
        GateInstanceEntity persistedGate = gateInstanceRepository.findById(gateId).orElseThrow();
        NodeExecutionEntity persistedNode = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        RunScheduleEntity persistedSchedule = runScheduleRepository.findById(scheduleId).orElseThrow();

        assertEquals(RunStatus.HUMAN_TAKEOVER, persistedRun.getStatus());
        assertEquals("review", persistedRun.getCurrentNodeId());
        assertEquals(0L, persistedRun.getResourceVersion());
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, persistedGate.getStatus());
        assertEquals(initialClosedAt, persistedGate.getClosedAt());
        assertEquals(0L, persistedGate.getResourceVersion());
        assertEquals(NodeExecutionStatus.WAITING_GATE, persistedNode.getStatus());
        assertNull(persistedNode.getFinishedAt());
        assertEquals(0L, persistedNode.getResourceVersion());
        assertEquals("human_takeover", persistedSchedule.getLastRunStatus());
        assertEquals(0L, persistedSchedule.getResourceVersion());
        assertEquals(auditCountBefore, auditEventRepository.countByRunId(runId));
        org.mockito.Mockito.verify(hookDispatchService, org.mockito.Mockito.never())
                .deliver(org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void webhookFailureAfterApprovalCommitDoesNotChangeCommittedAggregate() {
        org.mockito.Mockito.doThrow(new RuntimeException("simulated webhook failure"))
                .when(hookDispatchService).deliver(ids(runId, WebhookEvent.GATE_DECIDED));

        GateActionResult result = takeoverTransactions.approveHumanTakeover(
                approvalCommand("reviewer", Map.of("takeover_completion_mode", "approve_and_continue"))
        );

        assertEquals(RunStatus.QUEUED, result.run().getStatus());
        assertEquals(GateStatus.APPROVED, result.gate().getStatus());
        assertEquals(RunStatus.QUEUED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(GateStatus.APPROVED, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(NodeExecutionStatus.SUCCEEDED,
                nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getStatus());
        assertEquals(6L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void returnRejectsGateNodeRelationshipMismatchWithoutWrites() {
        UUID otherExecutionId = UUID.randomUUID();
        nodeExecutionRepository.save(NodeExecutionEntity.builder()
                .id(otherExecutionId)
                .runId(runId)
                .nodeId("other-review")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-08-29T10:15:30Z"))
                .build());

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.returnHumanTakeoverToGate(
                        runId,
                        gateId,
                        otherExecutionId,
                        gateVersion,
                        Map.of("takeover_completion_mode", "return_to_gate"),
                        "reviewer",
                        Map.of()
                )
        );

        assertEquals(RunStatus.HUMAN_TAKEOVER, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void approvalRejectsNodeNotWaitingAtGateWithoutWrites() {
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId).orElseThrow();
        execution.setStatus(NodeExecutionStatus.RUNNING);
        nodeExecutionRepository.save(execution);

        assertThrows(
                ConflictException.class,
                () -> takeoverTransactions.approveHumanTakeover(
                        approvalCommand("reviewer", Map.of("takeover_completion_mode", "approve_and_continue"))
                )
        );

        assertEquals(RunStatus.HUMAN_TAKEOVER, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, gateInstanceRepository.findById(gateId).orElseThrow().getStatus());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void gateTxApprovalOnlyCompletionRejectsGateNotInTakeover() {
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId).orElseThrow();
        gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);
        gate.setClosedAt(null);
        gateInstanceRepository.save(gate);

        assertThrows(
                ConflictException.class,
                () -> gateTxService.completeTakeover(
                        runId,
                        gateId,
                        nodeExecutionId,
                        Map.of("takeover_completion_mode", "approve_and_continue")
                )
        );

        GateInstanceEntity persisted = gateInstanceRepository.findById(gateId).orElseThrow();
        assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, persisted.getStatus());
        assertNull(persisted.getClosedAt());
        assertEquals(0L, auditEventRepository.countByRunId(runId));
    }

    private HumanTakeoverTxService.HumanTakeoverApprovalCommand approvalCommand(
            String actorId,
            Map<String, Object> completedPayload
    ) {
        return new HumanTakeoverTxService.HumanTakeoverApprovalCommand(
                runId,
                gateId,
                nodeExecutionId,
                gateVersion,
                completedPayload,
                actorId,
                Map.of("comment", "Approved", "reviewed_artifact_version_ids", java.util.List.of()),
                Map.of("commit_sha", "abc123", "repositories", java.util.List.of()),
                Map.of("comment", "Approved"),
                "{\"result\":\"approved\"}",
                "next-step"
        );
    }

    private GateApprovalTransitionCommand ordinaryApprovalCommand(
            long expectedNodeExecutionVersion
    ) {
        RunEntity run = runRepository.findById(runId).orElseThrow();
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId).orElseThrow();
        return new GateApprovalTransitionCommand(
                runId,
                gateId,
                nodeExecutionId,
                "review",
                gate.getResourceVersion(),
                GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateKind.HUMAN_APPROVAL,
                run.getResourceVersion(),
                expectedNodeExecutionVersion,
                "human_approval",
                "reviewer",
                "Approved",
                java.util.List.of(),
                Map.of("commit_sha", "abc123", "repositories", java.util.List.of()),
                "{\"result\":\"approved\"}",
                "next-step"
        );
    }

    private String prepareStartState() {
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setStatus(RunStatus.WAITING_GATE);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        runRepository.flush();

        RunScheduleEntity schedule = runScheduleRepository.findById(scheduleId).orElseThrow();
        schedule.setLastRunStatus("waiting_gate");
        runScheduleRepository.save(schedule);

        String previousPayload = "{\"human_approval_contract\":\"role_review_v1\",\"review_base_head_sha\":\"accepted-a\","
                + "\"takeover_completion_mode\":\"return_to_gate\","
                + "\"takeover_completed_at\":\"2026-08-29T10:00:00Z\"}";
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId).orElseThrow();
        gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);
        gate.setPayloadJson(previousPayload);
        gate.setClosedAt(null);
        gate = gateInstanceRepository.save(gate);
        runRepository.flush();
        gateVersion = gate.getResourceVersion();
        return previousPayload;
    }

    private HumanTakeoverTxService.HumanTakeoverStartCommand startCommand(
            long expectedVersion,
            Map<String, Object> takeoverPayload
    ) {
        return new HumanTakeoverTxService.HumanTakeoverStartCommand(
                runId,
                gateId,
                nodeExecutionId,
                expectedVersion,
                runRepository.findById(runId).orElseThrow().getResourceVersion(),
                nodeExecutionRepository.findById(nodeExecutionId).orElseThrow().getResourceVersion(),
                takeoverPayload,
                "reviewer",
                Map.of("comment", "Take over")
        );
    }

    private static final class BlockingJsonValue {
        private final CountDownLatch reached;
        private final CountDownLatch release;

        private BlockingJsonValue(CountDownLatch reached, CountDownLatch release) {
            this.reached = reached;
            this.release = release;
        }

        public String getValue() {
            reached.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release coordinated writer");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while coordinating writers", ex);
            }
            return "ready";
        }
    }
}
