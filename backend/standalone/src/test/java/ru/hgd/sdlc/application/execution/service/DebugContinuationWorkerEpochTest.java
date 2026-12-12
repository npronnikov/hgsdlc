package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DebugContinuationWorkerEpochTest {
    @Test
    void rejectedContinuationDispatchCanRetryWithoutDuplicatingAcceptedWorker() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).debugContinuationEpoch(1).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        DebugWorkerEpochService epochs = new DebugWorkerEpochService(runs);
        List<Runnable> queue = new ArrayList<>();
        AtomicBoolean accepting = new AtomicBoolean(false);
        TaskExecutor executor = task -> {
            if (!accepting.get()) throw new RejectedExecutionException("executor full");
            queue.add(task);
        };
        LegacyRunStepService steps = mock(LegacyRunStepService.class);
        RuntimeCommandService runtime = new RuntimeCommandService(mock(RunLifecycleService.class), steps,
                mock(GateDecisionService.class), mock(RunPublishService.class), mock(GateAskService.class),
                mock(RunCleanupService.class), executor, mock(ru.hgd.sdlc.application.authz.AuthorizationService.class),
                mock(RunFileEditUseCase.class));
        runtime.setEpochCoordination(epochs, new RunWorkflowLockService());

        assertFalse(runtime.tryDispatchContinuationStep(runId, 1));
        assertTrue(epochs.isQuiescent(runId));
        accepting.set(true);
        assertTrue(runtime.tryDispatchContinuationStep(runId, 1));
        assertFalse(runtime.tryDispatchContinuationStep(runId, 1));
        assertEquals(1, queue.size());
        queue.removeFirst().run();
        verify(steps, times(1)).processRunStep(runId);
        assertTrue(epochs.isQuiescent(runId));
        run.setDebugContinuationEpoch(2);
        assertFalse(runtime.tryDispatchContinuationStep(runId, 1));
        verify(steps, times(1)).processRunStep(runId);
    }

    @Test
    void queuedOldWorkerCannotRunAfterContinuationCommit() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).debugContinuationEpoch(0).build();
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        DebugWorkerEpochService epochs = new DebugWorkerEpochService(runs);
        List<Runnable> queue = new ArrayList<>();
        TaskExecutor executor = queue::add;
        LegacyRunStepService steps = mock(LegacyRunStepService.class);
        RuntimeCommandService runtime = new RuntimeCommandService(mock(RunLifecycleService.class), steps,
                mock(GateDecisionService.class), mock(RunPublishService.class), mock(GateAskService.class),
                mock(RunCleanupService.class), executor, mock(ru.hgd.sdlc.application.authz.AuthorizationService.class),
                mock(RunFileEditUseCase.class));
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
        RuntimeCommandService runtime = new RuntimeCommandService(lifecycle, mock(LegacyRunStepService.class),
                mock(GateDecisionService.class), mock(RunPublishService.class), mock(GateAskService.class),
                mock(RunCleanupService.class), queue::add,
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class), mock(RunFileEditUseCase.class));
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
                mock(LegacyRunStepService.class), mock(GateDecisionService.class), mock(RunPublishService.class),
                mock(GateAskService.class), mock(RunCleanupService.class), queue::add,
                mock(ru.hgd.sdlc.application.authz.AuthorizationService.class), mock(RunFileEditUseCase.class));
        runtime.setEpochCoordination(epochs, new RunWorkflowLockService());

        runtime.onGateFinalized(new GateReviewFinalizationService.Finalized(runId, 0));

        assertTrue(queue.isEmpty());
        assertTrue(epochs.isQuiescent(runId));
    }
}
