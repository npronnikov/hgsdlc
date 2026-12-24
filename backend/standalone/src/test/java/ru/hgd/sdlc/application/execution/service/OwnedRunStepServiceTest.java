package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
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
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunPreparation;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateKind;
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
import java.util.stream.Stream;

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
    private final OwnedHumanGateOpening humanGates = mock(OwnedHumanGateOpening.class);
    private final RunTerminalService terminals = mock(RunTerminalService.class);
    private final ExternalGateRunPreparation externalPreparation = mock(ExternalGateRunPreparation.class);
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
        steps = new RunStepService(runs, attempts, mapper, ai,
                beans.getBeanProvider(OwnedRunWorkspacePreparation.class), capacity, terminals,
                externalPreparation, humanGates, commands, stepTransitions);
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "STOPPING"})
    void inactiveOrStoppingRunCannotStartAnOwnedStep(RunStatus status) {
        var work = work(null);
        when(queue.findOwnedRun(worker, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(work, status)));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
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
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
        verifyNoInteractions(attempts, transactions, transitions, ai, commands, capacity);
    }

    @Test
    void missingCurrentNodePreservesInvalidTransitionCodeInDispatchAndFailureFinalization() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"different\",\"node_kind\":\"terminal\"}]}");
        var queued = prepareRun(run, null);
        var dispatchFailure = assertThrows(NodeFailureException.class,
                () -> steps.processOwnedTickStep(queued));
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
        when(ai.execute(any())).thenReturn(StepResult.NO_CONFIRMED_ADVANCE);
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
        verify(ai).execute(argThat(step -> matchesProposedStep(step, work, run, "ai")));
        verifyNoInteractions(transactions, transitions, commands);
    }

    @Test
    void aiWithoutCapacityRemainsQueuedWithoutLoadingOrCreatingAnAttempt() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(capacity.hasCapacity(runId)).thenReturn(false);
        assertEquals(Outcome.CAPACITY_UNAVAILABLE, steps.processOwnedTickStep(work));
        verify(capacity).hasCapacity(runId);
        verifyNoInteractions(attempts, transactions, transitions, ai, commands);
    }

    @Test
    void capacityFailureDuringOwnedAiStartReturnsCapacityOutcomeWithoutCancellation() {
        var run = run(RunStatus.QUEUED, "ai", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(capacity.hasCapacity(runId)).thenReturn(true);
        when(ai.execute(argThat(step -> step.queued().equals(work) && step.run() == run)))
                .thenThrow(new CapacityUnavailableException("ACP capacity unavailable", Map.of("max_live_processes", 1)));
        assertEquals(Outcome.CAPACITY_UNAVAILABLE, steps.processOwnedTickStep(work));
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
                null, null, null, List.of(), List.of(), null);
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

    static Stream<Arguments> humanGateStepResults() {
        return Stream.of(GateKind.HUMAN_INPUT, GateKind.HUMAN_APPROVAL).flatMap(kind -> Stream.of(
                Arguments.of(kind, StepResult.GATE_DECISION_APPLIED, Outcome.ADVANCED),
                Arguments.of(kind, StepResult.ROUTED, Outcome.ADVANCED),
                Arguments.of(kind, StepResult.WAITING_FOR_GATE, Outcome.PAUSED),
                Arguments.of(kind, StepResult.FAILURE_RECORDED, Outcome.ADVANCED),
                Arguments.of(kind, StepResult.FAILURE_RECORDED.withFailureBoundary(StepResult.TickBoundary.END_TICK),
                        Outcome.PAUSED),
                Arguments.of(kind, StepResult.NO_CONFIRMED_ADVANCE, Outcome.UNCHANGED)));
    }

    @ParameterizedTest
    @MethodSource("humanGateStepResults")
    void humanGateDispatchDoesNotDependOnAcpCapacityAndMapsTheExecutorResult(GateKind kind, StepResult result,
            Outcome expected) {
        String nodeKind = kind == GateKind.HUMAN_INPUT ? "human_input" : "human_approval";
        var run = run(RunStatus.QUEUED, nodeKind, "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, result == StepResult.GATE_DECISION_APPLIED ? UUID.randomUUID() : null);
        when(capacity.hasCapacity(runId)).thenReturn(false);
        when(humanGates.execute(any(), eq(kind))).thenReturn(result);

        assertEquals(expected, steps.processOwnedTickStep(work));

        verify(humanGates).execute(argThat(step -> matchesProposedStep(step, work, run, nodeKind)), eq(kind));
        verifyNoInteractions(capacity, workspace, transactions, transitions, ai, commands, externalPreparation, terminals);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void terminalEndsTheTickOnlyAfterItsTransactionIsConfirmed(boolean completed) {
        var run = run(RunStatus.QUEUED, "terminal", "AGENT_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(terminals.completeOwnedTerminalNode(eq(work), any())).thenReturn(completed);

        assertEquals(completed ? Outcome.PAUSED : Outcome.UNCHANGED, steps.processOwnedTickStep(work));

        var order = inOrder(workspace, capacity, terminals);
        order.verify(workspace).requireInitialReady(work);
        order.verify(capacity).stop(runId, "leave AI section at terminal node");
        order.verify(terminals).completeOwnedTerminalNode(eq(work), argThat(plan -> "terminal".equals(plan.nodeKind())
                && plan.attemptNo() == 1 && plan.checkpoint() == null));
        verifyNoInteractions(transactions, transitions, humanGates, externalPreparation);
    }

    static Stream<Arguments> externalGateStepResults() {
        return Stream.of(
                Arguments.of(StepResult.WAITING_EXTERNAL_GATE, Outcome.PAUSED),
                Arguments.of(StepResult.FAILURE_RECORDED.withFailureBoundary(StepResult.TickBoundary.END_TICK),
                        Outcome.PAUSED),
                Arguments.of(StepResult.NO_CONFIRMED_ADVANCE, Outcome.UNCHANGED));
    }

    @ParameterizedTest
    @MethodSource("externalGateStepResults")
    void externalGateDispatchesTheProposedAttemptAndMapsTheExecutorResult(StepResult result, Outcome expected) {
        var run = run(RunStatus.QUEUED, "external_gate", "EXTERNAL_GATE_PUSH_FAILED");
        var work = prepareRun(run, null);
        when(externalPreparation.execute(any())).thenReturn(result);

        assertEquals(expected, steps.processOwnedTickStep(work));

        verify(externalPreparation).execute(argThat(step -> matchesProposedStep(step, work, run, "external_gate")));
        verifyNoInteractions(capacity, workspace, transactions, transitions, ai, commands, humanGates, terminals);
    }

    static Stream<Arguments> commandStepResults() {
        return Stream.of(
                Arguments.of(StepResult.ROUTED, Outcome.ADVANCED),
                Arguments.of(StepResult.REVISITED, Outcome.ADVANCED),
                Arguments.of(StepResult.FAILURE_RECORDED, Outcome.ADVANCED),
                Arguments.of(StepResult.NO_CONFIRMED_ADVANCE, Outcome.UNCHANGED));
    }

    @ParameterizedTest
    @MethodSource("commandStepResults")
    void commandStepDispatchesTheProposedAttemptAndMapsTheExecutorResult(StepResult result, Outcome expected) {
        var run = run(RunStatus.QUEUED, "command", "COMMAND_EXECUTION_FAILED");
        var work = prepareRun(run, null);
        when(commands.execute(any())).thenReturn(result);

        assertEquals(expected, steps.processOwnedTickStep(work));

        verify(commands).execute(argThat(step -> matchesProposedStep(step, work, run, "command")));
        verifyNoInteractions(workspace, capacity, checkpoints, transactions, transitions, revisit, ai);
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
        assertEquals(StepResult.FAILURE_RECORDED, stepTransitions.finishOwnedFailure(work, failure));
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
        assertEquals(StepResult.FAILURE_RECORDED, stepTransitions.finishOwnedFailure(work, failure));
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
        assertEquals(StepResult.RETRY_QUEUED, stepTransitions.finishOwnedFailure(work, failure));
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

    private boolean matchesProposedStep(OwnedNodeStep step, RunWork work, RunEntity run, String kind) {
        return step.queued().equals(work) && step.run() == run && "step".equals(step.node().getId())
                && runId.equals(step.attempt().getRunId()) && "step".equals(step.attempt().getNodeId())
                && kind.equals(step.attempt().getNodeKind()) && step.attempt().getId() != null
                && step.attempt().getAttemptNo() == 1;
    }

    private RunWork work(UUID attemptId) {
        return new RunWork(runId, worker.workerId(), worker.incarnationId(), 5, "step", attemptId);
    }

    private NodeExecutionEntity attempt(int number, NodeExecutionStatus status, boolean current, String code) {
        return NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("step").nodeKind("ai")
                .attemptNo(number).status(status).currentLine(current).errorCode(code).build();
    }
}
