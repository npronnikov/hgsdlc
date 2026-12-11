package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun.Stage;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DueRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OwnedRunDispatcherTest {
    private final Identity worker = new Identity("worker-0", UUID.randomUUID());
    private final UUID runId = UUID.randomUUID();
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final ArrayDeque<Runnable> pool = new ArrayDeque<>();
    private final List<DispatchableRun> advances = new ArrayList<>();
    private final List<RunWork> stops = new ArrayList<>();
    private boolean reject;
    private boolean accepting = true;
    private OwnedRunDispatcher dispatcher;

    @BeforeEach
    void createDispatcher() {
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, task -> {
            if (reject) {
                throw new RejectedExecutionException("test pool is full");
            }
            pool.add(task);
        }, advances::add, stops::add);
    }

    @Test
    void rejectedWakeCanBeRecoveredByPollWithoutSubmittingTheSameRunTwice() {
        var queued = work(runId, 10, Stage.QUEUED);
        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.of(queued));
        when(queue.findDueOwned(worker.workerId(), null, 2))
                .thenReturn(List.of(new DueRun(runId, Instant.now(), 1)));

        reject = true;
        dispatcher.wake(runId);
        assertTrue(pool.isEmpty());

        reject = false;
        dispatcher.poll(2);
        dispatcher.wake(runId);
        dispatcher.poll(2);
        assertEquals(1, pool.size());

        pool.removeFirst().run();
        assertEquals(List.of(queued), advances);
        assertTrue(pool.isEmpty());
    }

    @Test
    void externalGateTimerSharesTheWakeReservationAndDefersAnUnchangedRunUntilTheNextTick() {
        var gate = work(runId, 10, Stage.WAITING_EXTERNAL_GATE);
        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.of(gate));
        when(queue.findDueOwnedExternalGates(worker.workerId(), null, 2))
                .thenReturn(List.of(new DueRun(runId, Instant.now(), 1)));

        dispatcher.pollExternalGates(2);
        dispatcher.wake(runId);
        assertEquals(1, pool.size());

        pool.removeFirst().run();
        assertEquals(List.of(gate), advances);
        assertTrue(pool.isEmpty());

        dispatcher.pollExternalGates(2);
        assertEquals(1, pool.size());

        accepting = false;
        pool.removeFirst().run();
        dispatcher.pollExternalGates(2);
        assertEquals(List.of(gate), advances);
        assertTrue(pool.isEmpty());
    }

    @Test
    void stopBypassesTheOccupiedPoolAndPreventsAQueuedWorkerFromAdvancing() {
        var queued = work(runId, 10, Stage.QUEUED);
        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.of(queued));
        dispatcher.wake(runId);
        assertEquals(1, pool.size());

        var stopping = work(runId, 11, Stage.STOPPING);
        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.of(stopping));
        reject = true;
        accepting = false;
        dispatcher.wake(runId);
        assertEquals(List.of(stopping.fence()), stops);

        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.empty());
        pool.removeFirst().run();
        assertTrue(advances.isEmpty());
        assertTrue(pool.isEmpty());
    }

    @Test
    void queuedTaskRereadsTheFenceAndSchedulesOnlyTheNewVersion() {
        var old = work(runId, 10, Stage.QUEUED);
        var replacement = work(runId, 11, Stage.QUEUED);
        when(queue.findDispatchable(worker, runId))
                .thenReturn(Optional.of(old)).thenReturn(Optional.of(replacement));

        dispatcher.wake(runId);
        pool.removeFirst().run();
        assertTrue(advances.isEmpty());
        assertEquals(1, pool.size());

        pool.removeFirst().run();
        assertEquals(List.of(replacement), advances);
        assertTrue(pool.isEmpty());
    }

    @Test
    void adjacentAiNodesStayInOneTaskAndTheShellStartsInANewTask() {
        var firstAi = work(runId, 10, Stage.QUEUED);
        var secondAi = work(runId, 12, Stage.QUEUED);
        var shell = work(runId, 14, Stage.QUEUED);
        var current = new AtomicReference<>(firstAi);
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> Optional.ofNullable(current.get()));
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            current.set(run.equals(firstAi) ? secondAi : run.equals(secondAi) ? shell : null);
        }, stops::add, new RunActivityRegistry(), (previous, next) -> next.equals(secondAi.fence()));

        dispatcher.wake(runId);
        assertEquals(1, pool.size());
        pool.removeFirst().run();
        assertEquals(List.of(firstAi, secondAi), advances);
        assertEquals(1, pool.size());
        pool.removeFirst().run();
        assertEquals(List.of(firstAi, secondAi, shell), advances);
        assertTrue(pool.isEmpty());
    }

    @Test
    void drainDuringTheRecheckOfAnAiContinuationPreventsItsTick() {
        var firstAi = work(runId, 10, Stage.QUEUED);
        var secondAi = work(runId, 12, Stage.QUEUED);
        var current = new AtomicReference<>(firstAi);
        var reads = new AtomicInteger();
        var activities = new RunActivityRegistry();
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> {
            if (reads.incrementAndGet() == 4) {
                activities.beginDrain();
                accepting = false;
            }
            return Optional.of(current.get());
        });
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            current.set(secondAi);
        }, stops::add, activities, (previous, next) -> next.equals(secondAi.fence()));

        dispatcher.wake(runId);
        pool.removeFirst().run();

        assertEquals(List.of(firstAi), advances);
        assertTrue(pool.isEmpty());
    }

    @Test
    void stopBetweenAdjacentNodesSignalsTheControlPathBeforeAnyNextTick() {
        var first = work(runId, 10, Stage.QUEUED);
        var stopping = work(runId, 12, Stage.STOPPING);
        var current = new AtomicReference<>(first);
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> Optional.of(current.get()));
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            current.set(stopping);
        }, stops::add, new RunActivityRegistry(), (previous, next) -> true);

        dispatcher.wake(runId);
        pool.removeFirst().run();
        assertEquals(List.of(first), advances);
        assertEquals(List.of(stopping.fence()), stops);
        assertTrue(pool.isEmpty());
    }

    @Test
    void wakeForAnotherIncarnationDoesNotInspectOrScheduleAnyRun() {
        assertFalse(dispatcher.wake(new Identity(worker.workerId(), UUID.randomUUID()), runId));
        assertTrue(pool.isEmpty());
        verifyNoInteractions(queue);
    }

    private DispatchableRun work(UUID id, long version, Stage stage) {
        return new DispatchableRun(new RunWork(id, worker.workerId(), worker.incarnationId(), version,
                "start", UUID.randomUUID()), stage);
    }
}
