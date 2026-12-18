package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OwnedHumanGateOpeningTest {
    private final AcpProcessLifecyclePort acp = mock(AcpProcessLifecyclePort.class);
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final GatePayloadBuilder payloads = mock(GatePayloadBuilder.class);
    private final GateTxService gates = mock(GateTxService.class);
    private final RunNodeTransitionTxService transitions = mock(RunNodeTransitionTxService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final OwnedHumanGateOpening opening = new OwnedHumanGateOpening(
            acp, queue, new HumanApprovalContract(new JsonPayloads(mapper)), payloads, gates, transitions);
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

    @Test
    void onlyNewLaunchSnapshotConstructorWritesContractMarker() throws Exception {
        var snapshot = new RunLaunchSnapshot("Feature", "isolated", "local", "require_all_gates", false,
                Map.of(), List.of(), List.of(), null, Map.of(), Map.of(), null);
        assertThat(mapper.readTree(mapper.writeValueAsString(snapshot)).path("human_approval_contract").asText())
                .isEqualTo(HumanApprovalContract.VERSION);
        assertThat(mapper.readValue("{}", RunLaunchSnapshot.class).humanApprovalContract()).isNull();
    }
}
