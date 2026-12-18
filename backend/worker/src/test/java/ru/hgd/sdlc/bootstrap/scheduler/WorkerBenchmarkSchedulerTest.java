package ru.hgd.sdlc.bootstrap.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatcher;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateDispatch;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;

import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkerBenchmarkSchedulerTest {
    private final WorkerSchedulerConfiguration configuration = new WorkerSchedulerConfiguration();
    private final WorkerRegistrationSession session = mock(WorkerRegistrationSession.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final RunActivityRegistry activities = new RunActivityRegistry();
    private final OwnedBenchmarkDispatcher candidates = mock(OwnedBenchmarkDispatcher.class);
    private final OwnedBenchmarkGateDispatch gates = mock(OwnedBenchmarkGateDispatch.class);
    private final ScheduledJobHandler.Context context = mock(ScheduledJobHandler.Context.class);

    @BeforeEach
    void ownerAndLease() {
        var owner = new WorkerRegistryRepository.Identity("benchmark-worker", UUID.randomUUID());
        var registration = new WorkerRegistryRepository.Registration(owner, URI.create("http://worker.invalid"),
                "/workspace", "test", 2);
        when(session.identity()).thenReturn(owner);
        when(session.acceptsWork()).thenReturn(true);
        when(registry.findByWorkerId(owner.workerId())).thenReturn(Optional.of(new WorkerRegistryRepository.Entry(
                registration, WorkerRegistryRepository.State.READY, Instant.now(), 0, false, null)));
        when(context.target()).thenReturn(SchedulerTarget.worker(owner.workerId(), owner.incarnationId()));
        when(context.ownsLease()).thenReturn(true);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void candidateFailureDoesNotSkipGateScanAndOriginalFailureIsPreserved(boolean secondFails) {
        var firstFailure = new IllegalStateException("candidate dispatch failure");
        var secondFailure = new IllegalArgumentException("gate dispatch failure");
        doThrow(firstFailure).when(candidates).tick();
        if (secondFails) {
            doThrow(secondFailure).when(gates).tick();
        }
        var handler = configuration.workerBenchmarkDispatch(session, activities, registry, candidates, gates);
        assertEquals(SchedulerJobName.BENCHMARK_DISPATCH, handler.job());

        var failure = assertThrows(IllegalStateException.class, () -> handler.execute(context));

        verify(candidates).tick();
        verify(gates).tick();
        assertSame(firstFailure, failure);
        assertArrayEquals(secondFails ? new Throwable[]{secondFailure} : new Throwable[0], failure.getSuppressed());
    }

    @Test
    void lostLeasePreventsGateScanAfterCandidateFailure() {
        doThrow(new SchedulerLeaseLostException()).when(candidates).tick();
        var handler = configuration.workerBenchmarkDispatch(session, activities, registry, candidates, gates);

        assertThrows(SchedulerLeaseLostException.class, () -> handler.execute(context));

        verify(gates, never()).tick();
    }

    @Test
    void gateFailureIsReportedAndBothScansRunOnTheFollowingInvocation() {
        var failure = new IllegalStateException("gate dispatch failure");
        doThrow(failure).doNothing().when(gates).tick();
        var handler = configuration.workerBenchmarkDispatch(session, activities, registry, candidates, gates);

        assertSame(failure, assertThrows(IllegalStateException.class, () -> handler.execute(context)));
        handler.execute(context);

        verify(candidates, times(2)).tick();
        verify(gates, times(2)).tick();
    }

    @Test
    void leaseThatExpiresDuringCandidateFailurePreventsGateScan() {
        var first = new IllegalStateException("candidate dispatch failure");
        doThrow(first).when(candidates).tick();
        when(context.ownsLease()).thenReturn(true, false);
        var handler = configuration.workerBenchmarkDispatch(session, activities, registry, candidates, gates);

        var lost = assertThrows(SchedulerLeaseLostException.class, () -> handler.execute(context));

        assertArrayEquals(new Throwable[]{first}, lost.getSuppressed());
        verify(gates, never()).tick();
    }

    @Test
    void prQueueFailureDoesNotPreventTheNextInvocation() {
        var runs = mock(RunPrStateService.class);
        var queue = mock(RunWorkerQueueRepository.class);
        var transitions = mock(RunPrMergeTransitions.class);
        doThrow(new IllegalStateException("PR poll failure")).doNothing().when(runs)
                .pollAwaitingMergeRuns(session, queue, transitions);
        var handler = configuration.workerPrQueue(session, activities, registry, runs, queue, transitions);
        assertEquals(SchedulerJobName.PR_QUEUE, handler.job());

        assertThrows(IllegalStateException.class, () -> handler.execute(context));
        handler.execute(context);

        verify(runs, times(2)).pollAwaitingMergeRuns(session, queue, transitions);
    }
}
