package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.result.StepResult.Kind;
import ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class OwnedHumanGateOpeningTest {
    private final AcpProcessLifecyclePort acp = mock(AcpProcessLifecyclePort.class);
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final GatePayloadBuilder payloads = mock(GatePayloadBuilder.class);
    private final GateTxService gates = mock(GateTxService.class);
    private final RunNodeTransitionTxService transitions = mock(RunNodeTransitionTxService.class);
    private final NodeExecutionTxService transactions = mock(NodeExecutionTxService.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ExecutionNodeExecutionRepository attempts = mock(ExecutionNodeExecutionRepository.class);
    private final OwnedGateInputApplier inputs = mock(OwnedGateInputApplier.class);
    private final OwnedGateApprovalApplier approvals = mock(OwnedGateApprovalApplier.class);
    private final OwnedRunWorkspacePreparation workspace = mock(OwnedRunWorkspacePreparation.class);
    private final RevisitWorkspaceService revisit = mock(RevisitWorkspaceService.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final OwnedStepTransitions stepTransitions = new OwnedStepTransitions(queue, runs, attempts, mapper,
            new DefaultListableBeanFactory().getBeanProvider(RunActivityRegistry.class), acp, transitions, revisit);
    private final OwnedHumanGateOpening opening = new OwnedHumanGateOpening(
            acp, stepTransitions, new HumanApprovalContract(new JsonPayloads(mapper)), payloads, gates, transitions,
            inputs, approvals, workspace, transactions, runs, attempts);
    private final RunWork work = new RunWork(UUID.randomUUID(), "worker", UUID.randomUUID(), 3L, "input",
            UUID.randomUUID());
    private final Identity owner = new Identity(work.workerId(), work.incarnationId());
    private final RunEntity run = RunEntity.builder().id(work.runId()).gateMode(RunGateMode.SKIP_ALL_GATES).build();
    private final NodeModel node = NodeModel.builder().id(work.nodeId()).nodeKind("human_input").build();
    private final NodeExecutionEntity attempt = NodeExecutionEntity.builder().id(work.attemptId()).build();

    @Test
    void staleAttemptCannotPrepareGateFilesOrWriteGateState() {
        var newer = new RunWork(work.runId(), work.workerId(), work.incarnationId(), work.resourceVersion() + 1,
                work.nodeId(), work.attemptId());
        when(queue.findOwnedRun(owner, work.runId())).thenReturn(Optional.of(new OwnedRun(newer, RunStatus.RUNNING)));

        assertThat(opening.open(work, run, node, attempt, GateKind.HUMAN_INPUT)).isFalse();

        verify(acp).stop(work.runId(), "leave AI section for input gate");
        verifyNoInteractions(payloads, gates, transitions);
    }

    @Test
    void skippedInputPreparesFilesBeforeCommittingItsTransition() {
        when(queue.findOwnedRun(owner, work.runId())).thenReturn(Optional.of(new OwnedRun(work, RunStatus.RUNNING)));
        when(transitions.skipOwnedHumanGate(work, GateKind.HUMAN_INPUT)).thenReturn(true);

        assertThat(opening.open(work, run, node, attempt, GateKind.HUMAN_INPUT)).isTrue();

        var order = inOrder(acp, queue, payloads, transitions);
        order.verify(acp).stop(work.runId(), "leave AI section for input gate");
        order.verify(queue).findOwnedRun(owner, work.runId());
        order.verify(payloads).createHumanInputOutputFiles(run, node, attempt);
        order.verify(transitions).skipOwnedHumanGate(work, GateKind.HUMAN_INPUT);
        order.verifyNoMoreInteractions();
        verifyNoInteractions(gates);
    }

    @Test
    void approvalWithoutLaunchContractCannotSkipGate() {
        var reviewWork = new RunWork(work.runId(), work.workerId(), work.incarnationId(), work.resourceVersion(),
                "review", work.attemptId());
        var review = NodeModel.builder().id(reviewWork.nodeId()).nodeKind("human_approval").assignee("TEAM_MEMBER").build();
        var legacyRun = RunEntity.builder().id(reviewWork.runId()).launchParamsJson("{}")
                .gateMode(RunGateMode.SKIP_ALL_GATES).build();
        when(queue.findOwnedRun(owner, reviewWork.runId())).thenReturn(Optional.of(new OwnedRun(reviewWork, RunStatus.RUNNING)));

        assertThatThrownBy(() -> opening.open(reviewWork, legacyRun, review, attempt, GateKind.HUMAN_APPROVAL))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Unsupported human approval contract: start a new run");
        verify(acp).stop(reviewWork.runId(), "leave AI section for approval gate");
        verifyNoInteractions(payloads, gates, transitions);
    }

    @ParameterizedTest
    @CsvSource({"HUMAN_INPUT,false", "HUMAN_APPROVAL,false", "HUMAN_INPUT,true"})
    void gateContinuationIsNotBlockedByAcpCapacity(GateKind kind, boolean rework) {
        var step = pendingGateStep(kind, rework);
        when(acp.hasCapacity(step.queued().runId())).thenReturn(false);
        preparePendingDecision(step, kind, rework, true);

        assertThat(opening.execute(step, kind)).isEqualTo(StepResult.GATE_DECISION_APPLIED);

        verifyPendingDecision(step, kind, rework);
        verifyNoInteractions(acp, workspace, transactions, transitions, payloads, gates, runs, attempts, queue);
    }

    @ParameterizedTest
    @CsvSource({"HUMAN_INPUT,false", "HUMAN_APPROVAL,false", "HUMAN_INPUT,true"})
    void rejectedPendingGateDecisionDoesNotStartANewAttempt(GateKind kind, boolean rework) {
        var step = pendingGateStep(kind, rework);
        preparePendingDecision(step, kind, rework, false);

        assertThat(opening.execute(step, kind)).isEqualTo(StepResult.NO_CONFIRMED_ADVANCE);

        verifyPendingDecision(step, kind, rework);
        verifyNoInteractions(acp, workspace, transactions, transitions, payloads, gates, runs, attempts, queue);
    }

    @Test
    void pendingInputReturnedToGateEndsTheTickWithoutStartingAnAttempt() {
        var step = pendingGateStep(GateKind.HUMAN_INPUT, false);
        when(inputs.applyIfPending(step.queued())).thenReturn(Optional.of(StepResult.WAITING_FOR_GATE));

        assertThat(opening.execute(step, GateKind.HUMAN_INPUT)).isEqualTo(StepResult.WAITING_FOR_GATE);

        verifyPendingDecision(step, GateKind.HUMAN_INPUT, false);
        verifyNoInteractions(acp, workspace, transactions, transitions, payloads, gates, runs, attempts, queue);
    }

    @ParameterizedTest
    @CsvSource({"REQUIRE_ALL_GATES,true,FAILURE_RECORDED,END_TICK",
            "SKIP_ALL_GATES,true,FAILURE_RECORDED,CONTINUE_IF_DISPATCHABLE",
            "REQUIRE_ALL_GATES,false,NO_CONFIRMED_ADVANCE,END_TICK",
            "SKIP_ALL_GATES,false,NO_CONFIRMED_ADVANCE,END_TICK"})
    void gateOpeningKeepsItsTickBoundaryWhenPreparationFails(RunGateMode mode, boolean recorded,
            Kind expectedKind, TickBoundary expectedBoundary) {
        var step = gateStep(GateKind.HUMAN_INPUT, mode, "GATE_INPUT_PREPARATION_FAILED");
        var committed = commitAttempt(step);
        doThrow(new ValidationException("input preparation failed"))
                .when(payloads).createHumanInputOutputFiles(committed.run(), step.node(), committed.attempt());
        when(transitions.recordOwnedNodeFailure(committed.work(), "GATE_INPUT_PREPARATION_FAILED",
                "input preparation failed", AuditEvent.NODE_VALIDATION_FAILED, Map.of())).thenReturn(recorded);

        assertThat(opening.execute(step, GateKind.HUMAN_INPUT)).isEqualTo(new StepResult(expectedKind, expectedBoundary));

        verify(payloads).createHumanInputOutputFiles(committed.run(), step.node(), committed.attempt());
        verify(transitions).recordOwnedNodeFailure(committed.work(), "GATE_INPUT_PREPARATION_FAILED",
                "input preparation failed", AuditEvent.NODE_VALIDATION_FAILED, Map.of());
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(gates, revisit);
    }

    @Test
    void invalidApprovalContractFailsBeforeTheWaitingBoundaryIsEstablished() {
        var step = gateStep(GateKind.HUMAN_APPROVAL, RunGateMode.REQUIRE_PO_GATES_ONLY,
                "GATE_APPROVAL_PREPARATION_FAILED");
        step.node().setAllowedRoles(List.of("TEAM_MEMBER"));
        step.run().setFlowSnapshotJson(step.run().getFlowSnapshotJson().replace("\"node_kind\":\"human_approval\"",
                "\"node_kind\":\"human_approval\",\"allowed_roles\":[\"TEAM_MEMBER\"]"));
        var committed = commitAttempt(step);
        when(transitions.recordOwnedNodeFailure(committed.work(), "GATE_APPROVAL_PREPARATION_FAILED",
                "human_approval allowed_roles is unsupported", AuditEvent.NODE_VALIDATION_FAILED, Map.of())).thenReturn(true);

        assertThat(opening.execute(step, GateKind.HUMAN_APPROVAL)).isEqualTo(StepResult.FAILURE_RECORDED);

        verify(transitions).recordOwnedNodeFailure(committed.work(), "GATE_APPROVAL_PREPARATION_FAILED",
                "human_approval allowed_roles is unsupported", AuditEvent.NODE_VALIDATION_FAILED, Map.of());
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(acp, payloads, gates, revisit);
    }

    @Test
    void gateStopFailureAfterTheWaitingBoundaryIsRecordedWithItsDetails() {
        var step = gateStep(GateKind.HUMAN_APPROVAL, null, "ACP_COMPLETION_STOP_UNCONFIRMED");
        var committed = commitAttempt(step);
        var details = Map.<String, Object>of("process", "fixture-process");
        doThrow(new AcpRuntimeException("STOP_FAILED", "not stopped", details)).when(acp)
                .stop(step.queued().runId(), "leave AI section for approval gate");
        when(transitions.recordOwnedNodeFailure(committed.work(), "ACP_COMPLETION_STOP_UNCONFIRMED", "not stopped",
                AuditEvent.NODE_EXECUTION_FAILED, details)).thenReturn(true);

        assertThat(opening.execute(step, GateKind.HUMAN_APPROVAL))
                .isEqualTo(new StepResult(Kind.FAILURE_RECORDED, TickBoundary.END_TICK));

        verify(acp).stop(step.queued().runId(), "leave AI section for approval gate");
        verify(transitions).recordOwnedNodeFailure(committed.work(), "ACP_COMPLETION_STOP_UNCONFIRMED", "not stopped",
                AuditEvent.NODE_EXECUTION_FAILED, details);
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(payloads, gates, revisit);
    }

    @ParameterizedTest
    @CsvSource({"REQUIRE_ALL_GATES,true,WAITING_FOR_GATE,END_TICK",
            "SKIP_ALL_GATES,true,ROUTED,CONTINUE_IF_DISPATCHABLE",
            "REQUIRE_ALL_GATES,false,NO_CONFIRMED_ADVANCE,END_TICK",
            "SKIP_ALL_GATES,false,NO_CONFIRMED_ADVANCE,END_TICK"})
    void gateOpeningDistinguishesAutoSkipFromWaitingAndARejectedTransition(RunGateMode mode, boolean opened,
            Kind expectedKind, TickBoundary expectedBoundary) {
        var step = gateStep(GateKind.HUMAN_INPUT, mode, "AGENT_EXECUTION_FAILED");
        var committed = commitAttempt(step);
        var assignee = RoleAssignments.DEFAULT_INPUT_ROLES.getFirst();
        if (mode == RunGateMode.SKIP_ALL_GATES) {
            when(transitions.skipOwnedHumanGate(committed.work(), GateKind.HUMAN_INPUT)).thenReturn(opened);
        } else {
            when(payloads.buildOwnedGatePayload(committed.run(), step.node(), committed.attempt())).thenReturn("payload");
            when(gates.openOwnedHumanGate(committed.work(), GateKind.HUMAN_INPUT, assignee, "payload")).thenReturn(opened);
        }

        assertThat(opening.execute(step, GateKind.HUMAN_INPUT)).isEqualTo(new StepResult(expectedKind, expectedBoundary));

        var order = inOrder(workspace, transactions, runs, attempts, acp, queue, payloads, gates, transitions);
        order.verify(workspace).requireInitialReady(step.queued());
        order.verify(transactions).recordStart(step.queued(), attemptPlan(step), null);
        order.verify(transactions).findCommittedStart(step.queued(), attemptPlan(step), null);
        order.verify(runs).findById(step.queued().runId());
        order.verify(attempts).findByIdAndRunId(step.attempt().getId(), step.queued().runId());
        order.verify(acp).stop(step.queued().runId(), "leave AI section for input gate");
        order.verify(queue).findOwnedRun(new Identity(step.queued().workerId(), step.queued().incarnationId()), step.queued().runId());
        order.verify(payloads).createHumanInputOutputFiles(committed.run(), step.node(), committed.attempt());
        if (mode == RunGateMode.SKIP_ALL_GATES) {
            order.verify(transitions).skipOwnedHumanGate(committed.work(), GateKind.HUMAN_INPUT);
            verifyNoInteractions(gates);
        } else {
            order.verify(payloads).buildOwnedGatePayload(committed.run(), step.node(), committed.attempt());
            order.verify(gates).openOwnedHumanGate(committed.work(), GateKind.HUMAN_INPUT, assignee, "payload");
            verifyNoInteractions(transitions);
        }
        order.verifyNoMoreInteractions();
        verifyNoInteractions(revisit);
    }

    @Test
    void rejectedGateStartDoesNotStopAcpOrPrepareGateFiles() {
        var step = gateStep(GateKind.HUMAN_INPUT, RunGateMode.REQUIRE_ALL_GATES, "AGENT_EXECUTION_FAILED");

        assertThat(opening.execute(step, GateKind.HUMAN_INPUT)).isEqualTo(StepResult.NO_CONFIRMED_ADVANCE);

        var order = inOrder(workspace, transactions);
        order.verify(workspace).requireInitialReady(step.queued());
        order.verify(transactions).recordStart(step.queued(), attemptPlan(step), null);
        verifyNoMoreInteractions(transactions);
        verifyNoInteractions(acp, runs, attempts, queue, payloads, gates, transitions, revisit);
    }

    @Test
    void preparationNodeFailurePreservesItsErrorCodeAuditAndDetails() {
        var step = gateStep(GateKind.HUMAN_INPUT, RunGateMode.REQUIRE_ALL_GATES, "MISSING_EXECUTION_CONTEXT");
        var committed = commitAttempt(step);
        var details = Map.<String, Object>of("artifact", "input.json");
        var failure = new NodeFailureException("MISSING_EXECUTION_CONTEXT", "Required gate artifact_ref is missing: input.json",
                false, details);
        doThrow(failure).when(payloads).buildOwnedGatePayload(committed.run(), step.node(), committed.attempt());
        when(transitions.recordOwnedNodeFailure(committed.work(), failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), details)).thenReturn(true);

        assertThat(opening.execute(step, GateKind.HUMAN_INPUT))
                .isEqualTo(new StepResult(Kind.FAILURE_RECORDED, TickBoundary.END_TICK));

        verify(transitions).recordOwnedNodeFailure(committed.work(), failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), details);
        verifyNoMoreInteractions(transitions);
        verifyNoInteractions(gates, revisit);
    }

    @Test
    void onlyNewLaunchSnapshotConstructorWritesContractMarker() throws Exception {
        var snapshot = new RunLaunchSnapshot("Feature", "isolated", "local", "require_all_gates", false,
                Map.of(), List.of(), List.of(), null, Map.of(), Map.of(), null);
        assertThat(mapper.readTree(mapper.writeValueAsString(snapshot)).path("human_approval_contract").asText())
                .isEqualTo(HumanApprovalContract.VERSION);
        assertThat(mapper.readValue("{}", RunLaunchSnapshot.class).humanApprovalContract()).isNull();
    }

    private OwnedNodeStep gateStep(GateKind kind, RunGateMode mode, String retryCode) {
        var queued = new RunWork(work.runId(), work.workerId(), work.incarnationId(), work.resourceVersion(), work.nodeId(), null);
        String nodeKind = kind.name().toLowerCase(Locale.ROOT);
        String snapshot = """
                {"id":"flow","version":"1.0","start_node_id":"input","failure_node_id":"done",
                 "nodes":[{"id":"input","node_kind":"%s","retry_policy":{"attempts":2,"on_errors":["%s"]},
                 "on_success":{"transition":"done"}},{"id":"done","node_kind":"terminal"}]}
                """.formatted(nodeKind, retryCode);
        var queuedRun = RunEntity.builder().id(queued.runId()).currentNodeId(queued.nodeId()).status(RunStatus.QUEUED)
                .resourceVersion(queued.resourceVersion()).gateMode(mode).flowSnapshotJson(snapshot).build();
        var node = NodeModel.builder().id(queued.nodeId()).nodeKind(nodeKind).build();
        var candidate = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(queued.runId()).nodeId(queued.nodeId())
                .nodeKind(nodeKind).attemptNo(1).build();
        return new OwnedNodeStep(queued, queuedRun, node, candidate);
    }

    private OwnedNodeStep pendingGateStep(GateKind kind, boolean rework) {
        var step = gateStep(kind, RunGateMode.REQUIRE_ALL_GATES, "AGENT_EXECUTION_FAILED");
        if (rework) {
            step.run().setQueuedReason(OwnedGateReworkCommand.REWORK_ACCEPTED);
        }
        var queued = step.queued();
        var candidate = step.attempt();
        candidate.setAttemptNo(2);
        var pending = new RunWork(queued.runId(), queued.workerId(), queued.incarnationId(), queued.resourceVersion(),
                queued.nodeId(), UUID.randomUUID());
        return new OwnedNodeStep(pending, step.run(), step.node(), candidate);
    }

    private void preparePendingDecision(OwnedNodeStep step, GateKind kind, boolean rework, boolean applied) {
        if (kind == GateKind.HUMAN_INPUT && !rework) {
            when(inputs.applyIfPending(step.queued())).thenReturn(Optional.of(
                    StepResult.confirmed(applied, StepResult.GATE_DECISION_APPLIED)));
        } else {
            when(approvals.applyIfPending(step.queued())).thenReturn(Optional.of(applied));
        }
    }

    private void verifyPendingDecision(OwnedNodeStep step, GateKind kind, boolean rework) {
        if (kind == GateKind.HUMAN_INPUT && !rework) {
            verify(inputs).applyIfPending(step.queued());
            verifyNoInteractions(approvals);
        } else {
            verify(approvals).applyIfPending(step.queued());
            verifyNoInteractions(inputs);
        }
    }

    private NodeExecutionTxService.AttemptPlan attemptPlan(OwnedNodeStep step) {
        var attempt = step.attempt();
        return new NodeExecutionTxService.AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
    }

    private CommittedGate commitAttempt(OwnedNodeStep step) {
        var queued = step.queued();
        var candidate = step.attempt();
        var active = new RunWork(queued.runId(), queued.workerId(), queued.incarnationId(), queued.resourceVersion() + 1,
                queued.nodeId(), candidate.getId());
        var current = RunEntity.builder().id(active.runId()).currentNodeId(active.nodeId()).status(RunStatus.RUNNING)
                .resourceVersion(active.resourceVersion()).gateMode(step.run().getGateMode())
                .flowSnapshotJson(step.run().getFlowSnapshotJson()).build();
        var execution = NodeExecutionEntity.builder().id(candidate.getId()).runId(candidate.getRunId())
                .nodeId(candidate.getNodeId()).nodeKind(candidate.getNodeKind()).attemptNo(candidate.getAttemptNo())
                .status(NodeExecutionStatus.RUNNING).build();
        when(transactions.recordStart(queued, attemptPlan(step), null)).thenReturn(true);
        when(transactions.findCommittedStart(queued, attemptPlan(step), null)).thenReturn(Optional.of(active));
        when(runs.findById(active.runId())).thenReturn(Optional.of(current));
        when(attempts.findByIdAndRunId(execution.getId(), active.runId())).thenReturn(Optional.of(execution));
        when(queue.findOwnedRun(new Identity(active.workerId(), active.incarnationId()), active.runId()))
                .thenReturn(Optional.of(new OwnedRun(active, RunStatus.RUNNING)));
        return new CommittedGate(active, current, execution);
    }

    private record CommittedGate(RunWork work, RunEntity run, NodeExecutionEntity attempt) {
    }
}
