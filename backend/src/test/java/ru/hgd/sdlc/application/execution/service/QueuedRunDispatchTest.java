package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.adapters.plugin.executor.LocalRunWorkerAdapter;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.GateDecisionTxService;
import ru.hgd.sdlc.application.execution.GateInputTxService;
import ru.hgd.sdlc.application.execution.RunManualRetryTxService;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QueuedRunDispatchTest {
    private final RunEntity run = RunEntity.builder().id(java.util.UUID.randomUUID())
            .status(RunStatus.QUEUED).currentNodeId("next").resourceVersion(3).debugContinuationEpoch(2)
            .queuedReason("executor_capacity").queuedAt(Instant.now()).build();
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final LegacyRunStepService steps = mock(LegacyRunStepService.class);
    private final DebugWorkerEpochService workers = new DebugWorkerEpochService(runs);
    private final RunWorkflowLockService locks = new RunWorkflowLockService();
    private final List<Runnable> tasks = new ArrayList<>();
    private final RunStateTxService state;
    private boolean rejecting;
    private final RuntimeCommandService runtime;

    QueuedRunDispatchTest() {
        when(runs.findById(run.getId())).thenAnswer(ignored -> Optional.of(run));
        when(runs.findByIdForUpdate(run.getId())).thenAnswer(ignored -> Optional.of(run));
        JsonPayloads json = new JsonPayloads(new ObjectMapper());
        ExecutionAuditEventRepository audits = mock(ExecutionAuditEventRepository.class);
        when(audits.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var clock = mock(ClockPort.class);
        var hooks = mock(AfterCommitHookDispatcher.class);
        var schedules = mock(ExecutionRunScheduleRepository.class);
        var attempts = mock(ExecutionNodeExecutionRepository.class);
        var workerQueue = mock(ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.class);
        var nodeTransitions = new RunNodeTransitionTxService(
                runs, schedules, attempts, audits, workerQueue, json, clock, hooks);
        state = spy(new RunStateTxService(runs, schedules,
                attempts, mock(ExecutionGateInstanceRepository.class),
                mock(RunRepositoryRepository.class), json,
                clock, hooks, mock(GateReviewOutcomeTxService.class),
                new HumanApprovalContract(json),
                mock(RunExternalGateBindingRepository.class),
                workerQueue, mock(RunRecoveryTxService.class), mock(RunManualRetryTxService.class), nodeTransitions, mock(GateInputTxService.class), mock(GateDecisionTxService.class)));
        runtime = runtimeWith(task -> {
            if (rejecting) throw new RejectedExecutionException("full");
            tasks.add(task);
        });
    }

    @Test
    void benchmarkAdmissionRejectionKeepsQueuedRunRetryableAndDoesNotOccupyAWorker() {
        run.setLaunchSource(ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK);
        var settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 0));
        runtime.setBenchmarkWork(new ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher(tasks::add, settings));
        assertFalse(runtime.tryDispatchQueuedRunStep(run.getId()));
        assertEquals(RunStatus.QUEUED, run.getStatus());
        assertTrue(workers.isQuiescent(run.getId()));
        assertTrue(tasks.isEmpty());
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        tasks.removeFirst().run();
        verify(steps).processRunStep(run.getId());
    }

    @Test
    void rejectedBenchmarkStartRemainsCreatedAndDuplicateSubmissionsAreSuppressed() {
        run.setLaunchSource(ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK);
        run.setStatus(RunStatus.CREATED);
        var settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 0));
        runtime.setBenchmarkWork(new ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher(tasks::add, settings));
        assertThrows(RejectedExecutionException.class, () -> runtime.dispatchStartRun(run.getId()));
        assertEquals(RunStatus.CREATED, run.getStatus());
        assertTrue(workers.isQuiescent(run.getId()));
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        runtime.dispatchStartRun(run.getId());
        runtime.dispatchStartRun(run.getId());
        assertEquals(1, tasks.size());
    }

    @Test
    void rejectedRunningBenchmarkContinuationReturnsToDurableQueue() {
        run.setLaunchSource(ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK);
        run.setStatus(RunStatus.RUNNING);
        var settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 0));
        runtime.setBenchmarkWork(new ru.hgd.sdlc.application.benchmark.BenchmarkWorkDispatcher(tasks::add, settings));
        runtime.dispatchProcessRunStep(run.getId());
        assertEquals(RunStatus.QUEUED, run.getStatus());
        assertEquals("executor_capacity", run.getQueuedReason());
        assertTrue(workers.isQuiescent(run.getId()));
    }

    @Test
    void acceptedJobStaysQueuedUntilWorkerClaimsItAndDuplicateWakeupsDoNotEnqueue() {
        var worker = new LocalRunWorkerAdapter(runtime);
        worker.wake(run.getId());
        assertEquals(1, tasks.size());
        worker.wake(run.getId());
        runtime.dispatchProcessRunStep(run.getId(), 2);
        assertFalse(runtime.tryDispatchQueuedRunStep(run.getId()));
        assertEquals(1, tasks.size());
        assertEquals(RunStatus.QUEUED, run.getStatus());
        verifyNoInteractions(steps);
        verify(runs, never()).save(any());
        doAnswer(ignored -> {
            assertEquals(RunStatus.RUNNING, run.getStatus());
            assertNull(run.getQueuedReason());
            verify(runs).save(run);
            return null;
        }).when(steps).processRunStep(run.getId());

        tasks.removeFirst().run();

        verify(steps).processRunStep(run.getId());
        assertTrue(workers.isQuiescent(run.getId()));
        assertFalse(runtime.tryDispatchQueuedRunStep(run.getId()));
    }

    @Test
    void rejectedSubmissionRemainsQueuedAndCanRetry() {
        rejecting = true;
        assertFalse(runtime.tryDispatchQueuedRunStep(run.getId()));
        assertEquals(RunStatus.QUEUED, run.getStatus());
        assertEquals("executor_capacity", run.getQueuedReason());
        assertTrue(workers.isQuiescent(run.getId()));
        verify(runs, never()).save(any());
        rejecting = false;
        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        tasks.removeFirst().run();
        verify(steps).processRunStep(run.getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "epoch", "version", "node", "purge", "delete"})
    void staleAcceptedJobDoesNotChangeStateOrExecute(String change) {
        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        switch (change) {
            case "cancel" -> run.setStatus(RunStatus.CANCELLED);
            case "epoch" -> run.setDebugContinuationEpoch(3);
            case "version" -> run.setResourceVersion(4);
            case "node" -> run.setCurrentNodeId("other");
            case "purge" -> run.setClearedAt(Instant.now());
            case "delete" -> when(runs.findByIdForUpdate(run.getId())).thenReturn(Optional.empty());
        }
        RunStatus status = run.getStatus();

        tasks.removeFirst().run();

        assertEquals(status, run.getStatus());
        verifyNoInteractions(steps);
        verify(runs, never()).save(any());
        assertTrue(workers.isQuiescent(run.getId()));
    }

    @Test
    void failedClaimDoesNotExecuteAndReleasesWorkerForRetry() {
        doThrow(new IllegalStateException("transaction failed"))
                .doCallRealMethod().when(state).markRunResumed(run.getId(), 2, 3, "next");
        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        tasks.removeFirst().run();
        assertEquals(RunStatus.QUEUED, run.getStatus());
        assertTrue(workers.isQuiescent(run.getId()));
        verifyNoInteractions(steps);

        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        tasks.removeFirst().run();
        verify(steps).processRunStep(run.getId());
    }

    @Test
    void staleEpochFromGateEventIsNotRecaptured() {
        runtime.onGateFinalized(new GateReviewFinalizationService.Finalized(run.getId(), 1));
        assertTrue(tasks.isEmpty());
        assertEquals(RunStatus.QUEUED, run.getStatus());
    }

    @Test
    void lateGateCallbackCannotDispatchAgainAfterSchedulerAlreadyStartedWorker() {
        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        doAnswer(ignored -> {
            assertEquals(RunStatus.RUNNING, run.getStatus());
            runtime.onGateFinalized(new GateReviewFinalizationService.Finalized(run.getId(), 2));
            assertTrue(tasks.isEmpty());
            run.setStatus(RunStatus.COMPLETED);
            return null;
        }).when(steps).processRunStep(run.getId());

        tasks.removeFirst().run();
        runtime.dispatchProcessRunStep(run.getId(), 2);

        assertTrue(tasks.isEmpty());
        verify(steps, times(1)).processRunStep(run.getId());
    }

    @Test
    void executorMayStartInlineBeforeSubmissionReturns() {
        RuntimeCommandService inline = runtimeWith(Runnable::run);
        doAnswer(ignored -> {
            assertEquals(RunStatus.RUNNING, run.getStatus());
            return null;
        }).when(steps).processRunStep(run.getId());

        assertTrue(inline.tryDispatchQueuedRunStep(run.getId()));

        verify(steps).processRunStep(run.getId());
        assertTrue(workers.isQuiescent(run.getId()));
    }

    private RuntimeCommandService runtimeWith(TaskExecutor executor) {
        RuntimeCommandService service = new RuntimeCommandService(mock(RunLifecycleService.class), steps,
                mock(GateDecisionService.class), mock(RunPublishService.class), mock(GateAskService.class),
                mock(RunCleanupService.class), executor, mock(AuthorizationService.class), mock(RunFileEditUseCase.class));
        service.setEpochCoordination(workers, locks);
        service.setQueuedRunCoordination(runs, state);
        return service;
    }
}
