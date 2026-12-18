package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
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
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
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
    private final AcpProcessLifecyclePort capacity = mock(AcpProcessLifecyclePort.class);
    private final NodeExecutionTxService transactions = mock(NodeExecutionTxService.class);
    private final RunNodeTransitionTxService transitions = mock(RunNodeTransitionTxService.class);
    private final OwnedRunWorkspacePreparation workspace = mock(OwnedRunWorkspacePreparation.class);
    private final CheckpointService checkpoints = mock(CheckpointService.class);
    private final RevisitWorkspaceService revisit = mock(RevisitWorkspaceService.class);
    private final AcpRuntimePort acp = mock(AcpRuntimePort.class);
    private RunStepService steps;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("workspace", workspace);
        beans.addBean("activities", new RunActivityRegistry());
        steps = new RunStepService(queue, runs, attempts, new ObjectMapper().findAndRegisterModules(), ai, inputs,
                approvals, beans.getBeanProvider(OwnedRunWorkspacePreparation.class),
                beans.getBeanProvider(RunActivityRegistry.class), capacity, mock(RunTerminalService.class),
                mock(ExternalGateRunPreparation.class), mock(ExternalGateOpenTxService.class), transactions, transitions,
                mock(OwnedHumanGateOpening.class), commands, checkpoints, revisit);
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "STOPPING"})
    void inactiveOrStoppingRunCannotStartAnOwnedStep(RunStatus status) {
        var work = work(null);
        when(queue.findOwnedRun(worker, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(work, status)));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));
        verifyNoInteractions(runs, attempts, transactions, transitions, ai, commands, capacity);
    }

    @Test
    void unsupportedKindInStoredSnapshotDoesNotStartAnAttempt() {
        var run = run(RunStatus.QUEUED, "unknown", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work, null, null));
        verifyNoInteractions(attempts, transactions, transitions, ai, commands, capacity);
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
    @ValueSource(strings = {"ACP_COMPLETION_OBSERVATION_LOST", "ACP_COMPLETION_STOP_UNCONFIRMED"})
    void completionFailureDoesNotInvokeConfiguredFlowRetry(String errorCode) {
        var run = run(RunStatus.RUNNING, "ai", errorCode);
        var active = attempt(1, NodeExecutionStatus.RUNNING, true, null);
        var work = prepareRun(run, active.getId());
        var failure = new NodeFailureException(errorCode, "completion unconfirmed", false);
        when(transitions.recordOwnedNodeFailure(work, errorCode, failure.getMessage(), failure.getAuditEventType(),
                failure.getDetails())).thenReturn(true);
        assertTrue(steps.finishOwnedFailure(work, failure));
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
        assertTrue(steps.finishOwnedFailure(work, failure));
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
        assertTrue(steps.finishOwnedFailure(work, failure));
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

    private RunWork work(UUID attemptId) {
        return new RunWork(runId, worker.workerId(), worker.incarnationId(), 5, "step", attemptId);
    }

    private NodeExecutionEntity attempt(int number, NodeExecutionStatus status, boolean current, String code) {
        return NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("step").nodeKind("ai")
                .attemptNo(number).status(status).currentLine(current).errorCode(code).build();
    }
}
