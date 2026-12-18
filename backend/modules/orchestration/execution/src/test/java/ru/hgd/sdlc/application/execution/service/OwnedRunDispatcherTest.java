package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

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
    void runQueueSharesTheExternalGateWakeReservationAndDefersAnUnchangedRunUntilTheNextTick() {
        var gate = work(runId, 10, Stage.WAITING_EXTERNAL_GATE);
        when(queue.findDispatchable(worker, runId)).thenReturn(Optional.of(gate));
        when(queue.findDueOwned(worker.workerId(), null, 2))
                .thenReturn(List.of(new DueRun(runId, Instant.now(), 1)));

        dispatcher.poll(2);
        dispatcher.wake(runId);
        assertEquals(1, pool.size());

        pool.removeFirst().run();
        assertEquals(List.of(gate), advances);
        assertTrue(pool.isEmpty());

        dispatcher.poll(2);
        assertEquals(1, pool.size());

        accepting = false;
        pool.removeFirst().run();
        dispatcher.poll(2);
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
    void adjacentAiNodesAndTheShellStayInOneTask() {
        var firstAi = work(runId, 10, Stage.QUEUED);
        var secondAi = work(runId, 12, Stage.QUEUED);
        var shell = work(runId, 14, Stage.QUEUED);
        var current = new AtomicReference<>(firstAi);
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> Optional.ofNullable(current.get()));
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            current.set(run.equals(firstAi) ? secondAi : run.equals(secondAi) ? shell : null);
        }, stops::add, new RunActivityRegistry(), (previous, next) -> true);

        dispatcher.wake(runId);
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

    @Test
    void queueOnlyReservesFreePlacesAndRefillsInOrderBeforeNextPoll() {
        var scanner = new ArrayDeque<Runnable>();
        try (var runPool = new RunExecutionPool(5)) {
            var pending = new ArrayList<DispatchableRun>();
            for (int i = 0; i < 10; i++) {
                UUID id = UUID.randomUUID();
                pending.add(work(id, 1, Stage.QUEUED));
                when(queue.findDispatchable(worker, id)).thenAnswer(ignored ->
                        pending.stream().filter(run -> run.fence().runId().equals(id)).findFirst());
            }
            when(queue.findDueOwned(eq(worker.workerId()), any(), eq(100))).thenAnswer(ignored ->
                    pending.stream().map(run -> new DueRun(run.fence().runId(), Instant.EPOCH, 1)).toList());
            var order = List.copyOf(pending);
            dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add,
                    run -> {
                        advances.add(run);
                        pending.remove(run);
                        return Outcome.ADVANCED;
                    }, stops::add, new RunActivityRegistry(), (previous, next) -> true, () -> null,
                    scanner::add, runPool::capacity);
            runPool.onCapacityChanged(dispatcher::onCapacityChanged);

            dispatcher.wake(order.getLast().fence().runId());
            dispatcher.wake(order.getFirst().fence().runId());
            assertEquals(1, scanner.size());
            scanner.removeFirst().run();
            assertEquals(5, pool.size());

            runPool.resize(4);
            pool.removeFirst().run();
            scanner.removeFirst().run();
            assertEquals(4, pool.size());
            pool.removeFirst().run();
            scanner.removeFirst().run();
            assertEquals(4, pool.size());

            while (!pool.isEmpty()) {
                pool.removeFirst().run();
                scanner.removeFirst().run();
            }
            assertEquals(order, advances);
            assertTrue(pending.isEmpty());
        }
    }

    @Test
    void capacityBlockedRunWaitsForSlotSignalAndOtherRunsContinue() {
        var scanner = new ArrayDeque<Runnable>();
        var blocked = work(runId, 10, Stage.QUEUED);
        UUID secondId = UUID.randomUUID();
        var second = work(secondId, 20, Stage.QUEUED);
        var pending = new ArrayList<>(List.of(blocked, second));
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored ->
                pending.contains(blocked) ? Optional.of(blocked) : Optional.empty());
        when(queue.findDispatchable(worker, secondId)).thenAnswer(ignored ->
                pending.contains(second) ? Optional.of(second) : Optional.empty());
        when(queue.findDueOwned(eq(worker.workerId()), any(), eq(100))).thenAnswer(ignored ->
                pending.stream().map(run -> new DueRun(run.fence().runId(), Instant.EPOCH, 1)).toList());
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        var cleanups = new AtomicInteger();
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            if (run.equals(blocked) && !ready.get()) {
                return Outcome.CAPACITY_UNAVAILABLE;
            }
            pending.remove(run);
            return Outcome.ADVANCED;
        }, stops::add, new RunActivityRegistry(), (previous, next) -> true,
                () -> cleanups::incrementAndGet, scanner::add, () -> 1);
        dispatcher.poll(100);
        scanner.removeFirst().run();
        pool.removeFirst().run();
        scanner.removeFirst().run();
        pool.removeFirst().run();
        scanner.removeFirst().run();
        assertEquals(List.of(blocked, second), advances);
        assertEquals(2, cleanups.get());
        assertTrue(pool.isEmpty());

        dispatcher.wake(runId);
        scanner.removeFirst().run();
        assertTrue(pool.isEmpty());
        ready.set(true);
        dispatcher.onSlotFreed();
        scanner.removeFirst().run();
        pool.removeFirst().run();
        scanner.removeFirst().run();
        assertEquals(List.of(blocked, second, blocked), advances);
        assertEquals(3, cleanups.get());
    }

    @Test
    void fastGateAnswerWaitsForTheProcessScopeBeforeStartingAnotherTick() {
        var scanner = new ArrayDeque<Runnable>();
        var gate = work(runId, 10, Stage.QUEUED);
        var afterGate = work(runId, 19, Stage.QUEUED);
        var current = new AtomicReference<>(gate);
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> Optional.ofNullable(current.get()));
        when(queue.findDueOwned(eq(worker.workerId()), any(), eq(100))).thenAnswer(ignored ->
                current.get() == null ? List.of() : List.of(new DueRun(runId, Instant.EPOCH, 1)));
        var cleanupCount = new AtomicInteger();
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            if (run.equals(gate)) {
                current.set(afterGate);
                return Outcome.PAUSED;
            }
            assertEquals(1, cleanupCount.get());
            current.set(null);
            return Outcome.ADVANCED;
        }, stops::add, new RunActivityRegistry(), (previous, next) -> true, () -> () -> {
            assertTrue(pool.isEmpty());
            cleanupCount.incrementAndGet();
        }, scanner::add, () -> 1);
        dispatcher.wake(runId);
        scanner.removeFirst().run();
        pool.removeFirst().run();
        assertEquals(List.of(gate), advances);
        assertEquals(1, cleanupCount.get());
        scanner.removeFirst().run();
        pool.removeFirst().run();
        assertEquals(List.of(gate, afterGate), advances);
        assertEquals(2, cleanupCount.get());
    }

    @Test
    void aWakeWhileUnchangedWorkIsReservedAllowsAnotherTickBeforeTheNextPoll() {
        var scanner = new ArrayDeque<Runnable>();
        var pending = work(runId, 10, Stage.QUEUED);
        var current = new AtomicReference<>(pending);
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> Optional.ofNullable(current.get()));
        when(queue.findDueOwned(eq(worker.workerId()), any(), eq(100))).thenAnswer(ignored ->
                current.get() == null ? List.of() : List.of(new DueRun(runId, Instant.EPOCH, 1)));
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            if (advances.size() == 1) {
                dispatcher.wake(runId);
                return Outcome.UNCHANGED;
            }
            current.set(null);
            return Outcome.ADVANCED;
        }, stops::add, new RunActivityRegistry(), (previous, next) -> true, () -> null, scanner::add, () -> 1);
        dispatcher.wake(runId);
        scanner.removeFirst().run();
        pool.removeFirst().run();
        scanner.removeFirst().run();
        assertEquals(1, pool.size());
        pool.removeFirst().run();
        scanner.removeFirst().run();
        assertEquals(List.of(pending, pending), advances);
        assertTrue(pool.isEmpty());
    }

    @Test
    void acceptedGateCommandRetriesAsSoonAsOrdinaryOwnerReadersReleaseTheWorkspace() {
        var scanner = new ArrayDeque<Runnable>();
        var activities = new RunActivityRegistry();
        var pending = work(runId, 10, Stage.QUEUED);
        var current = new AtomicReference<>(pending);
        when(queue.findDispatchable(worker, runId)).thenAnswer(ignored -> Optional.ofNullable(current.get()));
        when(queue.findDueOwned(eq(worker.workerId()), any(), eq(100))).thenAnswer(ignored ->
                current.get() == null ? List.of() : List.of(new DueRun(runId, Instant.EPOCH, 1)));
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> accepting, pool::add, run -> {
            advances.add(run);
            current.set(null);
            return Outcome.ADVANCED;
        }, stops::add, activities, (previous, next) -> true, () -> null, task -> {
            assertFalse(Thread.holdsLock(activities));
            scanner.add(task);
        }, () -> 1);
        try (var read = activities.enterWriter(runId)) {
            try (var anotherRead = activities.enterWriter(runId)) {
                dispatcher.wake(runId);
                scanner.removeFirst().run();
                pool.removeFirst().run();
                scanner.removeFirst().run();
                assertTrue(pool.isEmpty());
                assertTrue(advances.isEmpty());
            }
            assertTrue(scanner.isEmpty());
        }
        assertEquals(1, scanner.size(), "last active writer wakes the scanner without a new poll");
        scanner.removeFirst().run();
        pool.removeFirst().run();
        scanner.removeFirst().run();
        assertEquals(List.of(pending), advances);
        assertTrue(pool.isEmpty());
    }

    private DispatchableRun work(UUID id, long version, Stage stage) {
        return new DispatchableRun(new RunWork(id, worker.workerId(), worker.incarnationId(), version,
                "start", UUID.randomUUID()), stage);
    }
}
