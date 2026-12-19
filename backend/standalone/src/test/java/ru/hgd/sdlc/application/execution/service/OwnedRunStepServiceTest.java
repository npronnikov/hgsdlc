package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateOpenTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OwnedRunStepServiceTest {
    private final UUID runId = UUID.randomUUID();
    private final Identity worker = new Identity("worker-1", UUID.randomUUID());
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ExecutionNodeExecutionRepository attempts = mock(ExecutionNodeExecutionRepository.class);
    private final AiNodeExecutionService ai = mock(AiNodeExecutionService.class);
    private final OwnedCommandNodeExecutionService commands = mock(OwnedCommandNodeExecutionService.class);
    private final OwnedGateInputApplier inputs = mock(OwnedGateInputApplier.class);
    private final OwnedGateApprovalApplier approvals = mock(OwnedGateApprovalApplier.class);
    private final OwnedHumanGateOpening humanGates = mock(OwnedHumanGateOpening.class);
    private final RunTerminalService terminals = mock(RunTerminalService.class);
    private final ExternalGateRunPreparation externalPreparation = mock(ExternalGateRunPreparation.class);
    private final ExternalGateOpenTxService externalTransactions = mock(ExternalGateOpenTxService.class);
    private final AcpProcessLifecyclePort capacity = mock(AcpProcessLifecyclePort.class);
    private final NodeExecutionTxService transactions = mock(NodeExecutionTxService.class);
    private final RunNodeTransitionTxService transitions = mock(RunNodeTransitionTxService.class);
    private final OwnedRunWorkspacePreparation workspace = mock(OwnedRunWorkspacePreparation.class);
    private final CheckpointService checkpoints = mock(CheckpointService.class);
    private final RevisitWorkspaceService revisit = mock(RevisitWorkspaceService.class);
    private final AcpRuntimePort acp = mock(AcpRuntimePort.class);
    private OwnedStepTransitions stepTransitions;
    private RunStepService steps;

    @BeforeEach
    void setUp() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("workspace", workspace);
        beans.registerSingleton("activities", new RunActivityRegistry());
        var mapper = new ObjectMapper().findAndRegisterModules();
        stepTransitions = new OwnedStepTransitions(queue, runs, attempts, mapper,
                beans.getBeanProvider(RunActivityRegistry.class), capacity, transitions, revisit);
        steps = new RunStepService(runs, attempts, mapper, ai, inputs, approvals,
                beans.getBeanProvider(OwnedRunWorkspacePreparation.class), capacity, terminals,
                externalPreparation, externalTransactions, transactions, humanGates, commands, checkpoints,
                stepTransitions);
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "STOPPING"})
    void inactiveOrStoppingRunCannotStartAnOwnedStep(RunStatus status) {
        var work = work(null);
        when(queue.findOwnedRun(worker, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(work, status)));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));
        verifyNoInteractions(runs, attempts, transactions, transitions, ai, commands, capacity);
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"QUEUED", "RUNNING"})
    void ownershipGuardRequiresEveryFenceFieldAndTheExpectedStatus(RunStatus status) {
        var current = work(UUID.randomUUID());
        when(queue.findOwnedRun(worker, runId))
                .thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(current, status)));
        assertTrue(stepTransitions.isOwnedWorkAt(current, status));

        var mismatched = List.of(
                new RunWork(UUID.randomUUID(), current.workerId(), current.incarnationId(), current.resourceVersion(),
                        current.nodeId(), current.attemptId()),
                new RunWork(current.runId(), "another-worker", current.incarnationId(), current.resourceVersion(),
                        current.nodeId(), current.attemptId()),
                new RunWork(current.runId(), current.workerId(), UUID.randomUUID(), current.resourceVersion(),
                        current.nodeId(), current.attemptId()),
                new RunWork(current.runId(), current.workerId(), current.incarnationId(), current.resourceVersion() + 1,
                        current.nodeId(), current.attemptId()),
                new RunWork(current.runId(), current.workerId(), current.incarnationId(), current.resourceVersion(),
                        "another-node", current.attemptId()),
                new RunWork(current.runId(), current.workerId(), current.incarnationId(), current.resourceVersion(),
                        current.nodeId(), UUID.randomUUID()));
        for (var differentFence : mismatched) {
            when(queue.findOwnedRun(worker, runId))
                    .thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(differentFence, status)));
            assertFalse(stepTransitions.isOwnedWorkAt(current, status));
        }
        when(queue.findOwnedRun(worker, runId))
                .thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(current, RunStatus.STOPPING)));
        assertFalse(stepTransitions.isOwnedWorkAt(current, status));
        verifyNoInteractions(runs, attempts, transactions, transitions, capacity, revisit);
    }

    @Test
    void unsupportedKindInStoredSnapshotDoesNotStartAnAttempt() {
        var run = run(RunStatus.QUEUED, "unknown", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));
        verifyNoInteractions(attempts, transactions, transitions, ai, commands, capacity);
    }

    @Test
    void missingCurrentNodePreservesInvalidTransitionCodeInDispatchAndFailureFinalization() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"different\",\"node_kind\":\"terminal\"}]}");
        var queued = prepareRun(run, null);
        var dispatchFailure = assertThrows(NodeFailureException.class,
                () -> steps.processOwnedTickStep(queued, null, null));
        assertEquals("INVALID_TRANSITION", dispatchFailure.getErrorCode());
        assertEquals("Node not found in flow: step", dispatchFailure.getMessage());

        run.setStatus(RunStatus.RUNNING);
        var active = prepareRun(run, UUID.randomUUID());
        var completionFailure = assertThrows(NodeFailureException.class,
                () -> stepTransitions.finishOwnedFailure(active,
                        new NodeFailureException("AGENT_EXECUTION_FAILED", "agent failed", false)));
        assertEquals("INVALID_TRANSITION", completionFailure.getErrorCode());
        assertEquals(dispatchFailure.getMessage(), completionFailure.getMessage());
        verifyNoInteractions(attempts, transactions, transitions, ai, commands, capacity, revisit);
    }

    @Test
    void unchangedAiStepReturnsControlToTheDispatcherWithoutAnotherAttempt() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(capacity.hasCapacity(runId)).thenReturn(true);
        when(ai.executeOwned(eq(steps), isNull(), eq(work), eq(run), any(), any(), any())).thenReturn(false);
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));
        verify(ai).executeOwned(eq(steps), isNull(), eq(work), eq(run), any(),
                argThat(attempt -> runId.equals(attempt.getRunId()) && "step".equals(attempt.getNodeId())
                        && attempt.getAttemptNo() == 1), any());
        verifyNoInteractions(transactions, transitions, commands);
    }

    @Test
    void aiWithoutCapacityRemainsQueuedWithoutLoadingOrCreatingAnAttempt() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(capacity.hasCapacity(runId)).thenReturn(false);
        assertEquals(Outcome.CAPACITY_UNAVAILABLE, steps.processOwnedTickStep(work, null, null));
        verify(capacity).hasCapacity(runId);
        verifyNoInteractions(attempts, transactions, transitions, ai, commands);
    }

    @Test
    void capacityFailureDuringOwnedAiStartReturnsCapacityOutcomeWithoutCancellation() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(capacity.hasCapacity(runId)).thenReturn(true);
        when(ai.executeOwned(eq(steps), isNull(), eq(work), eq(run), any(), any(), any()))
                .thenThrow(new CapacityUnavailableException("ACP capacity unavailable", Map.of("max_live_processes", 1)));
        assertEquals(Outcome.CAPACITY_UNAVAILABLE, steps.processOwnedTickStep(work, null, null));
        verifyNoInteractions(transactions, transitions, commands);
    }

    @Test
    void physicalCapacityBackstopCannotCommitOrCancelAnAttemptBeforeThePrompt() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var attempt = attempt(1, NodeExecutionStatus.CREATED, true, null);
        var work = work(null);
        var checkpoint = new PreparedCheckpoint("a".repeat(40), "refs/checkpoints/step/1", Instant.now(),
                "checkpoint_prepared", List.of());
        when(checkpoints.preparePreAttemptCheckpoint(run, attempt)).thenReturn(checkpoint);
        var node = NodeModel.builder().id("step").nodeKind("ai").instruction("Implement").build();
        var root = Path.of(run.getWorkspaceRoot());
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), AcpRuntimeSnapshots.node(node),
                AcpRuntimeSnapshots.attempt(attempt), "codex", root, root.resolve("prompt.md"),
                root.resolve("stdout.log"), root.resolve("stderr.log"), null, run.getAiSessionMode(), null,
                null, null, null, List.of(), Map.of(), "");
        when(acp.prepareNodeTurn(request)).thenThrow(new CapacityUnavailableException("ACP capacity unavailable", Map.of()));
        var start = new OwnedAcpAttemptStart(acp, transactions, workspace, checkpoints);
        assertThrows(CapacityUnavailableException.class,
                () -> start.execute(work, run, attempt, () -> new OwnedAcpAttemptStart.PreparedInvocation(request, null, null)));
        verify(acp).prepareNodeTurn(request);
        verify(acp, never()).prompt(any());
        verifyNoInteractions(transactions, transitions);
    }

    @Test
    void checkpointValidationFailurePreventsAcpPreparationAndAttemptCommit() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var attempt = attempt(1, NodeExecutionStatus.CREATED, true, null);
        var work = work(null);
        when(checkpoints.preparePreAttemptCheckpoint(run, attempt)).thenThrow(new ValidationException("quarantine dirty"));
        var start = new OwnedAcpAttemptStart(acp, transactions, workspace, checkpoints);
        @SuppressWarnings("unchecked")
        Supplier<OwnedAcpAttemptStart.PreparedInvocation> invocation = mock(Supplier.class);
        var error = assertThrows(ValidationException.class, () -> start.execute(work, run, attempt, invocation));
        assertEquals("quarantine dirty", error.getMessage());
        verifyNoInteractions(invocation, acp, transactions, transitions);
    }

    @ParameterizedTest
    @ValueSource(strings = {"human_input", "human_approval"})
    void gateContinuationIsNotBlockedByAcpCapacity(String kind) {
        var run = run(RunStatus.QUEUED, kind, "AGENT_EXECUTION_FAILED");
        var pendingGate = attempt(1, NodeExecutionStatus.WAITING_GATE, true, null);
        var work = prepareRun(run, pendingGate.getId());
        when(capacity.hasCapacity(runId)).thenReturn(false);
        if ("human_input".equals(kind)) {
            when(inputs.applyIfPending(work)).thenReturn(Optional.of(true));
        } else {
            when(approvals.applyIfPending(work)).thenReturn(Optional.of(true));
        }
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work, null, null));
        verifyNoInteractions(capacity, transactions, transitions, ai, commands);
        if ("human_input".equals(kind)) {
            verify(inputs).applyIfPending(work);
            verifyNoInteractions(approvals);
        } else {
            verify(approvals).applyIfPending(work);
            verifyNoInteractions(inputs);
        }
    }

    @ParameterizedTest
    @CsvSource({"human_input,false", "human_approval,false", "human_input,true"})
    void rejectedPendingGateDecisionDoesNotStartANewAttempt(String kind, boolean rework) {
        var run = run(RunStatus.QUEUED, kind, "AGENT_EXECUTION_FAILED");
        if (rework) {
            run.setQueuedReason(RunStepService.REWORK_ACCEPTED);
        }
        var work = prepareRun(run, UUID.randomUUID());
        if ("human_input".equals(kind) && !rework) {
            when(inputs.applyIfPending(work)).thenReturn(Optional.of(false));
        } else {
            when(approvals.applyIfPending(work)).thenReturn(Optional.of(false));
        }

        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));

        if ("human_input".equals(kind) && !rework) {
            verify(inputs).applyIfPending(work);
            verifyNoInteractions(approvals);
        } else {
            verify(approvals).applyIfPending(work);
            verifyNoInteractions(inputs);
        }
        verifyNoInteractions(workspace, transactions, transitions, humanGates, capacity);
    }

    @ParameterizedTest
    @CsvSource({"REQUIRE_ALL_GATES,true,PAUSED", "SKIP_ALL_GATES,true,ADVANCED",
            "REQUIRE_ALL_GATES,false,UNCHANGED", "SKIP_ALL_GATES,false,UNCHANGED"})
    void gateOpeningKeepsItsTickBoundaryWhenPreparationFails(RunGateMode mode, boolean recorded, Outcome expected) {
        var run = run(RunStatus.QUEUED, "human_input", "GATE_INPUT_PREPARATION_FAILED");
        run.setGateMode(mode);
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "human_input");
        when(humanGates.open(any(), eq(run), any(), same(attempt), eq(GateKind.HUMAN_INPUT)))
                .thenThrow(new ValidationException("input preparation failed"));
        when(transitions.recordOwnedNodeFailure(any(), eq("GATE_INPUT_PREPARATION_FAILED"),
                eq("input preparation failed"), eq(AuditEvent.NODE_VALIDATION_FAILED), eq(Map.of()))).thenReturn(recorded);

        assertEquals(expected, steps.processOwnedTickStep(work, null, null));

        var active = activeWork(work, attempt);
        verify(humanGates).open(eq(active), eq(run), any(), same(attempt), eq(GateKind.HUMAN_INPUT));
        verify(transitions).recordOwnedNodeFailure(eq(active), eq("GATE_INPUT_PREPARATION_FAILED"),
                eq("input preparation failed"), eq(AuditEvent.NODE_VALIDATION_FAILED), eq(Map.of()));
        verifyNoMoreInteractions(transitions);
    }

    @Test
    void invalidApprovalContractFailsBeforeTheWaitingBoundaryIsEstablished() {
        var run = run(RunStatus.QUEUED, "human_approval", "GATE_APPROVAL_PREPARATION_FAILED");
        run.setGateMode(RunGateMode.REQUIRE_PO_GATES_ONLY);
        run.setFlowSnapshotJson(run.getFlowSnapshotJson().replace("\"node_kind\":\"human_approval\"",
                "\"node_kind\":\"human_approval\",\"allowed_roles\":[\"TEAM_MEMBER\"]"));
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "human_approval");
        when(transitions.recordOwnedNodeFailure(any(), eq("GATE_APPROVAL_PREPARATION_FAILED"),
                eq("human_approval allowed_roles is unsupported"), eq(AuditEvent.NODE_VALIDATION_FAILED), eq(Map.of())))
                .thenReturn(true);

        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work, null, null));

        verify(transitions).recordOwnedNodeFailure(eq(activeWork(work, attempt)),
                eq("GATE_APPROVAL_PREPARATION_FAILED"), eq("human_approval allowed_roles is unsupported"),
                eq(AuditEvent.NODE_VALIDATION_FAILED), eq(Map.of()));
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(humanGates);
    }

    @Test
    void gateStopFailureAfterTheWaitingBoundaryIsRecordedWithItsDetails() {
        var run = run(RunStatus.QUEUED, "human_approval", "ACP_COMPLETION_STOP_UNCONFIRMED");
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "human_approval");
        var details = Map.<String, Object>of("process", "fixture-process");
        when(humanGates.open(any(), eq(run), any(), same(attempt), eq(GateKind.HUMAN_APPROVAL)))
                .thenThrow(new AcpRuntimeException("STOP_FAILED", "not stopped", details));
        when(transitions.recordOwnedNodeFailure(any(), eq("ACP_COMPLETION_STOP_UNCONFIRMED"), eq("not stopped"),
                eq(AuditEvent.NODE_EXECUTION_FAILED), eq(details))).thenReturn(true);

        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(work, null, null));

        verify(transitions).recordOwnedNodeFailure(eq(activeWork(work, attempt)),
                eq("ACP_COMPLETION_STOP_UNCONFIRMED"), eq("not stopped"), eq(AuditEvent.NODE_EXECUTION_FAILED), eq(details));
        verifyNoMoreInteractions(transitions);
    }

    @ParameterizedTest
    @CsvSource({"REQUIRE_ALL_GATES,true,PAUSED", "SKIP_ALL_GATES,true,ADVANCED",
            "REQUIRE_ALL_GATES,false,UNCHANGED", "SKIP_ALL_GATES,false,UNCHANGED"})
    void gateOpeningDistinguishesAutoSkipFromWaitingAndARejectedTransition(RunGateMode mode, boolean opened,
            Outcome expected) {
        var run = run(RunStatus.QUEUED, "human_input", "AGENT_EXECUTION_FAILED");
        run.setGateMode(mode);
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "human_input");
        when(humanGates.open(any(), eq(run), any(), same(attempt), eq(GateKind.HUMAN_INPUT))).thenReturn(opened);

        assertEquals(expected, steps.processOwnedTickStep(work, null, null));

        verify(humanGates).open(eq(activeWork(work, attempt)), eq(run), any(), same(attempt), eq(GateKind.HUMAN_INPUT));
        verifyNoInteractions(transitions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void terminalEndsTheTickOnlyAfterItsTransactionIsConfirmed(boolean completed) {
        var run = run(RunStatus.QUEUED, "terminal", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(terminals.completeOwnedTerminalNode(eq(work), any())).thenReturn(completed);

        assertEquals(completed ? Outcome.PAUSED : Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));

        var order = inOrder(workspace, capacity, terminals);
        order.verify(workspace).requireInitialReady(work);
        order.verify(capacity).stop(runId, "leave AI section at terminal node");
        order.verify(terminals).completeOwnedTerminalNode(eq(work), argThat(plan -> "terminal".equals(plan.nodeKind())
                && plan.attemptNo() == 1 && plan.checkpoint() == null));
        verifyNoInteractions(transactions, transitions, humanGates, externalPreparation);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void externalGateCommitsAnAttemptBeforePreparationAndEndsTheTickOnlyAfterOpening(boolean opened) {
        var run = run(RunStatus.QUEUED, "external_gate", "EXTERNAL_GATE_PUSH_FAILED");
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "external_gate");
        var prepared = mock(ExternalGateRunPreparation.PreparedGate.class);
        when(externalPreparation.prepare(eq(run), any(), any())).thenReturn(Optional.of(prepared));
        when(externalTransactions.openOwnedExternalGate(any(), eq(prepared))).thenReturn(opened);

        assertEquals(opened ? Outcome.PAUSED : Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));

        var order = inOrder(workspace, transactions, capacity, externalPreparation, externalTransactions);
        order.verify(workspace).requireInitialReady(work);
        order.verify(transactions).recordStart(eq(work), any(), isNull());
        order.verify(transactions).findCommittedStart(eq(work), any(), isNull());
        order.verify(capacity).stop(runId, "leave AI section at external gate");
        order.verify(externalPreparation).prepare(eq(run), any(), any());
        order.verify(externalTransactions).openOwnedExternalGate(activeWork(work, attempt), prepared);
        verifyNoInteractions(transitions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recordedExternalGatePreparationFailureEndsTheTick(boolean recorded) {
        var failure = new NodeFailureException("EXTERNAL_GATE_PUSH_FAILED", "could not push", false);
        var run = run(RunStatus.QUEUED, "external_gate", failure.getErrorCode());
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "external_gate");
        when(externalPreparation.prepare(eq(run), any(), any())).thenThrow(failure);
        when(transitions.recordOwnedNodeFailure(any(), eq(failure.getErrorCode()), eq(failure.getMessage()),
                eq(failure.getAuditEventType()), eq(failure.getDetails()))).thenReturn(recorded);

        assertEquals(recorded ? Outcome.PAUSED : Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));

        verify(transitions).recordOwnedNodeFailure(activeWork(work, attempt), failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), failure.getDetails());
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(externalTransactions);
    }

    @Test
    void commandFenceLostAfterCheckpointPreparationPreventsPhysicalExecution() {
        var run = run(RunStatus.QUEUED, "command", "COMMAND_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        var newer = new RunWork(runId, worker.workerId(), worker.incarnationId(), work.resourceVersion() + 1,
                work.nodeId(), work.attemptId());
        var checkpoint = new PreparedCheckpoint("a".repeat(40), "refs/checkpoints/step/1", Instant.now(),
                "checkpoint_prepared", List.of());
        when(checkpoints.preparePreAttemptCheckpoint(eq(run), any())).thenAnswer(call -> {
            when(queue.findOwnedRun(worker, runId)).thenReturn(
                    Optional.of(new RunWorkerQueueRepository.OwnedRun(newer, RunStatus.QUEUED)));
            return checkpoint;
        });
        when(transactions.recordStart(eq(work), any(), isNull())).thenAnswer(call -> {
            assertEquals(newer, queue.findOwnedRun(worker, runId).orElseThrow().fence());
            return false;
        });

        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));

        var order = inOrder(workspace, capacity, checkpoints, transactions);
        order.verify(workspace).requireInitialReady(work);
        order.verify(capacity).stop(runId, "leave AI section for shell command");
        order.verify(checkpoints).preparePreAttemptCheckpoint(eq(run), any());
        order.verify(transactions).recordStart(eq(work), argThat(plan -> checkpoint.equals(plan.checkpoint())
                && "command".equals(plan.nodeKind()) && plan.attemptNo() == 1), isNull());
        verifyNoMoreInteractions(transactions);
        verifyNoInteractions(commands, transitions);
    }

    @Test
    void commandFailureUsesTheExistingFailureTransitionEvenWithAConfiguredRetryPolicy() {
        var failure = new NodeFailureException("COMMAND_EXECUTION_FAILED", "command failed", false);
        var run = run(RunStatus.QUEUED, "command", failure.getErrorCode());
        var work = prepareRun(run, null);
        var attempt = commitAttempt(work, run, "command");
        when(commands.invokeOwned(any(), eq(run), any(), same(attempt))).thenThrow(failure);
        when(transitions.recordOwnedNodeFailure(any(), eq(failure.getErrorCode()), eq(failure.getMessage()),
                eq(failure.getAuditEventType()), eq(failure.getDetails()))).thenReturn(true);

        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work, null, null));

        verify(transitions).recordOwnedNodeFailure(activeWork(work, attempt), failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), failure.getDetails());
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(revisit);
        verify(attempts, never()).findByRunIdAndNodeIdOrderByAttemptNoDesc(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACP_COMPLETION_OBSERVATION_LOST", "ACP_COMPLETION_STOP_UNCONFIRMED"})
    void completionFailureDoesNotInvokeConfiguredFlowRetry(String errorCode) {
        var run = run(RunStatus.RUNNING, "ai", errorCode);
        var active = attempt(1, NodeExecutionStatus.RUNNING, true, null);
        var work = prepareRun(run, active.getId());
        var failure = new NodeFailureException(errorCode, "completion unconfirmed", false);
        when(transitions.recordOwnedNodeFailure(work, errorCode, failure.getMessage(), failure.getAuditEventType(),
                failure.getDetails())).thenReturn(true);
        assertTrue(stepTransitions.finishOwnedFailure(work, failure));
        verify(transitions).recordOwnedNodeFailure(work, errorCode, failure.getMessage(), failure.getAuditEventType(),
                failure.getDetails());
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(revisit, capacity, transactions);
    }

    @Test
    void retryBudgetCountsInactiveFailuresAndCannotBeResetByCapacityDeferral() {
        var run = run(RunStatus.RUNNING, "ai", "AGENT_EXECUTION_FAILED");
        var current = attempt(3, NodeExecutionStatus.RUNNING, true, null);
        var prior = attempt(2, NodeExecutionStatus.FAILED, false, "AGENT_EXECUTION_FAILED");
        var first = attempt(1, NodeExecutionStatus.FAILED, false, "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, current.getId());
        when(attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step")).thenReturn(List.of(current, prior, first));
        var failure = new NodeFailureException("AGENT_EXECUTION_FAILED", "agent failed", false);
        var limit = new RunNodeTransitionTxService.RetryLimit(2, 2);
        when(transitions.recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(), failure.getAuditEventType(),
                failure.getDetails(), limit)).thenReturn(true);
        assertTrue(stepTransitions.finishOwnedFailure(work, failure));
        verify(transitions).recordOwnedNodeFailure(work, failure.getErrorCode(), failure.getMessage(), failure.getAuditEventType(),
                failure.getDetails(), limit);
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(revisit, capacity);
    }

    @Test
    void perAttemptAutoRetryUsesExactFailedIdAndCountsInactiveFailures() {
        var run = run(RunStatus.RUNNING, "ai", "AGENT_EXECUTION_FAILED");
        var current = attempt(2, NodeExecutionStatus.RUNNING, true, null);
        var prior = attempt(1, NodeExecutionStatus.FAILED, false, "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, current.getId());
        when(attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step")).thenReturn(List.of(current, prior));
        var checkpoint = new RevisitCheckpoint(current.getId(), 1, "step", "a".repeat(40), "refs/checkpoints/step/2", List.of());
        when(revisit.restoreOwnedRetry(run, current.getId())).thenReturn(checkpoint);
        var failure = new NodeFailureException("AGENT_EXECUTION_FAILED", "agent failed", false);
        var limit = new RunNodeTransitionTxService.RetryLimit(2, 1);
        when(transitions.queueOwnedRetry(work, checkpoint, failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), failure.getDetails(), limit)).thenReturn(true);
        assertTrue(stepTransitions.finishOwnedFailure(work, failure));
        var order = inOrder(capacity, revisit, transitions);
        order.verify(capacity).stop(runId, "restore checkpoint before AI retry");
        order.verify(revisit).restoreOwnedRetry(run, current.getId());
        order.verify(transitions).queueOwnedRetry(work, checkpoint, failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), failure.getDetails(), limit);
    }

    private RunEntity run(RunStatus status, String kind, String retryCode) {
        String snapshot = """
                {"id":"flow","version":"1.0","canonical_name":"flow@1.0","start_node_id":"step","failure_node_id":"done",
                 "nodes":[{"id":"step","node_kind":"%s","retry_policy":{"attempts":2,"on_errors":["%s"]},
                 "on_success":{"transition":"done"}},{"id":"done","node_kind":"terminal"}]}
                """.formatted(kind, retryCode);
        return RunEntity.builder().id(runId).currentNodeId("step").status(status).resourceVersion(5)
                .flowSnapshotJson(snapshot).checkpointMode("PER_ATTEMPT").aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .workspaceRoot("/tmp/test-workspace/" + runId).build();
    }

    private RunWork prepareRun(RunEntity run, UUID attemptId) {
        var work = work(attemptId);
        when(queue.findOwnedRun(worker, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(work, run.getStatus())));
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        return work;
    }

    private NodeExecutionEntity commitAttempt(RunWork queued, RunEntity run, String kind) {
        var attempt = NodeExecutionEntity.builder().runId(runId).nodeId(queued.nodeId()).nodeKind(kind)
                .attemptNo(1).status(NodeExecutionStatus.RUNNING).build();
        when(transactions.recordStart(eq(queued), any(), isNull())).thenReturn(true);
        when(transactions.findCommittedStart(eq(queued), any(), isNull())).thenAnswer(call -> {
            var plan = call.getArgument(1, NodeExecutionTxService.AttemptPlan.class);
            attempt.setId(plan.attemptId());
            var active = activeWork(queued, attempt);
            run.setStatus(RunStatus.RUNNING);
            run.setResourceVersion(active.resourceVersion());
            when(queue.findOwnedRun(worker, runId)).thenReturn(
                    Optional.of(new RunWorkerQueueRepository.OwnedRun(active, RunStatus.RUNNING)));
            when(attempts.findByIdAndRunId(attempt.getId(), runId)).thenReturn(Optional.of(attempt));
            return Optional.of(active);
        });
        return attempt;
    }

    private RunWork activeWork(RunWork queued, NodeExecutionEntity attempt) {
        return new RunWork(queued.runId(), queued.workerId(), queued.incarnationId(), queued.resourceVersion() + 1,
                queued.nodeId(), attempt.getId());
    }

    private RunWork work(UUID attemptId) {
        return new RunWork(runId, worker.workerId(), worker.incarnationId(), 5, "step", attemptId);
    }

    private NodeExecutionEntity attempt(int number, NodeExecutionStatus status, boolean current, String code) {
        return NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("step").nodeKind("ai")
                .attemptNo(number).status(status).currentLine(current).errorCode(code).build();
    }
}
