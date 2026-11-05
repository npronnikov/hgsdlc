package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DebugContinuationWorkerEpochTest {
    @Test
    void queuedOldWorkerCannotRunAfterContinuationCommit() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).debugContinuationEpoch(0).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        DebugWorkerEpochService epochs = new DebugWorkerEpochService(runs);
        List<Runnable> queue = new ArrayList<>();
        TaskExecutor executor = queue::add;
        RunStepService steps = mock(RunStepService.class);
        RuntimeCommandService runtime = new RuntimeCommandService(mock(RunLifecycleService.class), steps,
                mock(GateDecisionService.class), mock(RunPublishService.class), mock(GateAskService.class),
                mock(RunCleanupService.class), executor, mock(ru.hgd.sdlc.application.authz.AuthorizationService.class),
                mock(RunCodeEditService.class));
        runtime.setEpochCoordination(epochs, new RunWorkflowLockService());

        runtime.dispatchProcessRunStep(runId);
        assertFalse(epochs.isQuiescent(runId));
        run.setDebugContinuationEpoch(1);
        queue.removeFirst().run();

        verify(steps, never()).processRunStep(runId);
        assertTrue(epochs.isQuiescent(runId));
    }

    @Test
    void queuedStartIsTrackedAndCannotRestartAfterEpochChanges() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).debugContinuationEpoch(0).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        DebugWorkerEpochService epochs = new DebugWorkerEpochService(runs);
        List<Runnable> queue = new ArrayList<>();
        RunLifecycleService lifecycle = mock(RunLifecycleService.class);
        RuntimeCommandService runtime = new RuntimeCommandService(lifecycle, mock(RunStepService.class),
                mock(GateDecisionService.class), mock(RunPublishService.class), mock(GateAskService.class),
                mock(RunCleanupService.class), queue::add,
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class), mock(RunCodeEditService.class));
        runtime.setEpochCoordination(epochs, new RunWorkflowLockService());

        runtime.dispatchStartRun(runId);
        assertFalse(epochs.isQuiescent(runId));
        run.setDebugContinuationEpoch(1);
        queue.removeFirst().run();

        verify(lifecycle, never()).startRun(runId);
        assertTrue(epochs.isQuiescent(runId));
    }

    @Test
    void gateEventDeliveredLateKeepsEpochCapturedAtFinalization() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).debugContinuationEpoch(1).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        DebugWorkerEpochService epochs = new DebugWorkerEpochService(runs);
        List<Runnable> queue = new ArrayList<>();
        RuntimeCommandService runtime = new RuntimeCommandService(mock(RunLifecycleService.class),
                mock(RunStepService.class), mock(GateDecisionService.class), mock(RunPublishService.class),
                mock(GateAskService.class), mock(RunCleanupService.class), queue::add,
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class), mock(RunCodeEditService.class));
        runtime.setEpochCoordination(epochs, new RunWorkflowLockService());

        runtime.onGateFinalized(new GateReviewFinalizationService.Finalized(runId, 0));

        assertTrue(queue.isEmpty());
        assertTrue(epochs.isQuiescent(runId));
    }
}
