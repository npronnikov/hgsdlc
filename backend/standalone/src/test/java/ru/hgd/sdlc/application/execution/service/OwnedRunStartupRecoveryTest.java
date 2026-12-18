package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchRecovery;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class OwnedRunStartupRecoveryTest {
    private final Identity worker = new Identity("worker-1", UUID.randomUUID());
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final OwnedRunRecoveryState state = mock(OwnedRunRecoveryState.class);
    private final PublishPipelineTxService publish = mock(PublishPipelineTxService.class);
    private final OwnedRunStopFinalizer stops = mock(OwnedRunStopFinalizer.class);
    private final DebugContinuationTxService continuations = mock(DebugContinuationTxService.class);
    private final ExternalGateDispatchRecovery gates = mock(ExternalGateDispatchRecovery.class);
    private final OwnedRunStartupRecovery recovery = new OwnedRunStartupRecovery(queue, state, publish, stops, continuations, gates);

    @Test
    void reconcilesRunAndDebugStateBeforeExternalGateRecovery() {
        var active = work(RunStatus.RUNNING);
        var publishing = work(RunStatus.WAITING_PUBLISH);
        var stopping = work(RunStatus.STOPPING);
        var failed = work(RunStatus.FAILED);
        var restoring = work(RunStatus.CANCELLED);
        when(queue.findInterruptedRuns(worker, null, 100)).thenReturn(List.of(active, publishing, stopping, failed));
        when(queue.findInterruptedDebugRestores(worker, null, 100)).thenReturn(List.of(restoring));
        when(state.reconcileInterruptedOwnedExecution(active.fence(), active.status())).thenReturn(true);
        when(publish.interruptOwnedPublish(publishing.fence())).thenReturn(true);
        when(stops.finishStop(stopping.fence())).thenReturn(true);
        when(state.releaseOwnedRetryReservation(failed.fence())).thenReturn(true);
        when(continuations.reconcileInterruptedRestore(restoring.fence(), restoring.status())).thenReturn(true);
        when(gates.recoverBeforeReady(worker)).thenReturn(true);

        assertTrue(recovery.reconcileBeforeReady(worker));

        var order = inOrder(state, publish, stops, continuations, gates);
        order.verify(state).reconcileInterruptedOwnedExecution(active.fence(), active.status());
        order.verify(publish).interruptOwnedPublish(publishing.fence());
        order.verify(stops).finishStop(stopping.fence());
        order.verify(state).releaseOwnedRetryReservation(failed.fence());
        order.verify(continuations).reconcileInterruptedRestore(restoring.fence(), restoring.status());
        order.verify(gates).recoverBeforeReady(worker);
    }

    @Test
    void unsuccessfulRunReconciliationLeavesOwnerUnreadyAndDoesNotRecoverExternalGates() {
        var active = work(RunStatus.RUNNING);
        when(queue.findInterruptedRuns(worker, null, 100)).thenReturn(List.of(active));
        when(state.reconcileInterruptedOwnedExecution(active.fence(), active.status())).thenReturn(false);
        assertFalse(recovery.reconcileBeforeReady(worker));
        verifyNoInteractions(publish, stops, continuations, gates);
    }

    private OwnedRun work(RunStatus status) {
        return new OwnedRun(new RunWork(UUID.randomUUID(), worker.workerId(), worker.incarnationId(), 10,
                "step", UUID.randomUUID()), status);
    }
}
