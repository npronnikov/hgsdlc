package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun.Stage;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DueRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

public class OwnedRunDispatcher implements RunWorkerAdapter {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunDispatcher.class);
    private static final int DEFAULT_PAGE_SIZE = 100;

    private final Identity worker;
    private final RunWorkerQueueRepository queue;
    private final BooleanSupplier admittingWork;
    private final Executor executor;
    private final Function<DispatchableRun, Outcome> advance;
    private final Consumer<RunWork> signalStop;
    private final RunActivityRegistry activities;
    private final BiPredicate<RunWork, RunWork> canContinue;
    private final Supplier<? extends AutoCloseable> openTask;
    private final Executor scanner;
    private final IntSupplier capacity;
    private final ConcurrentMap<UUID, Reservation> reservedRuns = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, Deferred> deferredWork = new ConcurrentHashMap<>();
    private final AtomicBoolean scanScheduled = new AtomicBoolean();
    private final AtomicBoolean scanRequested = new AtomicBoolean();
    private final AtomicBoolean retryDeferred = new AtomicBoolean();
    private final AtomicLong retryEpoch = new AtomicLong();
    private volatile int scanPageSize = DEFAULT_PAGE_SIZE;

    public OwnedRunDispatcher(Identity worker, RunWorkerQueueRepository queue, BooleanSupplier admittingWork,
            Executor executor, Consumer<DispatchableRun> advance, Consumer<RunWork> signalStop) {
        this(worker, queue, admittingWork, executor, advance, signalStop, new RunActivityRegistry());
    }

    public OwnedRunDispatcher(Identity worker, RunWorkerQueueRepository queue, BooleanSupplier admittingWork,
            Executor executor, Consumer<DispatchableRun> advance, Consumer<RunWork> signalStop,
            RunActivityRegistry activities) {
        this(worker, queue, admittingWork, executor, advance, signalStop, activities, null);
    }

    public OwnedRunDispatcher(Identity worker, RunWorkerQueueRepository queue, BooleanSupplier admittingWork,
            Executor executor, Consumer<DispatchableRun> advance, Consumer<RunWork> signalStop,
            RunActivityRegistry activities, BiPredicate<RunWork, RunWork> canContinue) {
        this(worker, queue, admittingWork, executor, run -> {
            advance.accept(run);
            return Outcome.ADVANCED;
        }, signalStop, activities, canContinue, () -> null, null, () -> Integer.MAX_VALUE);
    }

    /** The scanner serializes reservations and retains the unreserved queue in the database. */
    public OwnedRunDispatcher(Identity worker, RunWorkerQueueRepository queue, BooleanSupplier admittingWork,
            Executor executor, Function<DispatchableRun, Outcome> advance, Consumer<RunWork> signalStop,
            RunActivityRegistry activities, BiPredicate<RunWork, RunWork> canContinue,
            Supplier<? extends AutoCloseable> openTask, Executor scanner, IntSupplier capacity) {
        this.worker = worker;
        this.queue = queue;
        this.admittingWork = admittingWork;
        this.executor = executor;
        this.advance = advance;
        this.signalStop = signalStop;
        this.activities = activities;
        this.canContinue = canContinue;
        this.openTask = openTask;
        this.scanner = scanner;
        this.capacity = capacity;
    }

    /** Accepts a signal for the current generation and a Run assigned to this worker. */
    public boolean wake(Identity destination, UUID runId) {
        if (!worker.equals(destination)) {
            return false;
        }
        var pending = queue.findDispatchable(worker, runId);
        if (pending.isPresent()) {
            wake(pending.get());
            return true;
        }
        return queue.findOwnedRun(worker, runId).isPresent();
    }

    @Override
    public void wake(UUID runId) {
        queue.findDispatchable(worker, runId).ifPresent(this::wake);
    }

    private void wake(DispatchableRun run) {
        if (scanner == null || run.stage() == Stage.STOPPING) {
            dispatch(run);
        } else {
            UUID runId = run.fence().runId();
            var reservation = reservedRuns.get(runId);
            if (reservation != null) {
                reservation.wakePending.set(true);
            }
            // Mark a reserved task first, then clear any published deferral. If the
            // task releases its reservation concurrently, at least one path sees the wake.
            deferredWork.computeIfPresent(runId, (id, deferred) ->
                    deferred.reason() == Outcome.CAPACITY_UNAVAILABLE ? deferred : null);
            requestScan(false);
        }
    }

    public void poll(int pageSize) {
        if (pageSize < 1) {
            throw new IllegalArgumentException("Run queue page size must be positive");
        }
        if (scanner == null) {
            scan(pageSize);
            return;
        }
        scanPageSize = pageSize;
        requestScan(true);
    }

    @EventListener(AcpSlotFreedEvent.class)
    public void onSlotFreed() {
        requestScan(true);
    }

    public void onCapacityChanged() {
        requestScan(false);
    }

    private void requestScan(boolean permitRetry) {
        if (scanner == null) {
            return;
        }
        if (permitRetry) {
            retryEpoch.incrementAndGet();
            retryDeferred.set(true);
        }
        scanRequested.set(true);
        scheduleScan();
    }

    private void scheduleScan() {
        if (!scanScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            scanner.execute(this::drainSignals);
        } catch (RejectedExecutionException stopped) {
            scanScheduled.set(false);
            log.debug("Worker queue scanner rejected wake on {}", worker.workerId());
        }
    }

    private void drainSignals() {
        try {
            while (scanRequested.getAndSet(false)) {
                if (retryDeferred.getAndSet(false)) {
                    deferredWork.clear();
                }
                scan(scanPageSize);
            }
        } catch (RuntimeException failure) {
            log.warn("Worker queue scan failed on {}", worker.workerId(), failure);
        } finally {
            scanScheduled.set(false);
            if (scanRequested.get()) {
                scheduleScan();
            }
        }
    }

    private void scan(int pageSize) {
        DueRun cursor = null;
        while (true) {
            var page = queue.findDueOwned(worker.workerId(), cursor, pageSize);
            for (var candidate : page) {
                // STOPPING is ordered first and must be visited even when the execution pool is full.
                if (candidate.priority() > 0 && !hasFreePlace()) {
                    return;
                }
                queue.findDispatchable(worker, candidate.runId()).ifPresent(this::dispatch);
            }
            if (page.size() < pageSize) {
                return;
            }
            cursor = page.getLast();
        }
    }

    private boolean hasFreePlace() {
        return reservedRuns.size() < capacity.getAsInt();
    }

    private void dispatch(DispatchableRun run) {
        RunWork fence = run.fence();
        if (run.stage() == Stage.STOPPING) {
            signalStop.accept(fence);
            return;
        }
        if (!admittingWork.getAsBoolean() || !activities.admitsTaskProgress(fence.runId()) || !hasFreePlace()) {
            return;
        }

        UUID runId = fence.runId();
        var deferred = deferredWork.get(runId);
        if (deferred != null && run.equals(deferred.work())) {
            return;
        }
        Reservation reservation = new Reservation();
        if (reservedRuns.putIfAbsent(runId, reservation) != null) {
            return;
        }
        if (reservedRuns.size() > capacity.getAsInt()) {
            reservedRuns.remove(runId, reservation);
            return;
        }
        try {
            executor.execute(() -> drive(run, reservation));
        } catch (RejectedExecutionException rejected) {
            reservedRuns.remove(runId, reservation);
            log.debug("Worker executor rejected run {} on {}", runId, worker.workerId());
        }
    }

    private void drive(DispatchableRun scheduled, Reservation reservation) {
        UUID runId = scheduled.fence().runId();
        DispatchableRun last = scheduled;
        Outcome outcome = Outcome.UNCHANGED;
        long observedEpoch = retryEpoch.get();
        try (var writer = scanner == null ? activities.enterWriter(runId) : activities.enterWhenIdle(runId);
             var task = openTask.get()) {
            DispatchableRun current = scheduled;
            while (admittingWork.getAsBoolean()
                    && queue.findDispatchable(worker, runId).filter(current::equals).isPresent()
                    && activities.admitsTaskProgress(runId)) {
                last = current;
                observedEpoch = retryEpoch.get();
                reservation.wakePending.set(false);
                outcome = advance.apply(current);
                if (outcome != Outcome.ADVANCED || canContinue == null) {
                    break;
                }
                var next = queue.findDispatchable(worker, runId).orElse(null);
                if (next == null || next.stage() != Stage.QUEUED || current.equals(next)
                        || !canContinue.test(current.fence(), next.fence())) {
                    break;
                }
                current = next;
            }
        } catch (RunActivityRegistry.RunBusyException busy) {
            outcome = Outcome.WORKSPACE_BUSY;
            log.debug("Worker deferred run {} until its workspace writers finish", runId);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            log.debug("Worker skipped revoked work for run {}", runId);
        } catch (RuntimeException failure) {
            log.warn("Worker tick failed for run {}", runId, failure);
            if (scanner == null) {
                throw failure;
            }
        } catch (Exception failure) {
            log.warn("Worker task cleanup failed for run {}", runId, failure);
        } finally {
            // Publish the deferral BEFORE releasing the reservation. A concurrent scanner must
            // never enqueue the same unchanged work just because a place became free.
            Deferred deferred = new Deferred(last, outcome, reservation);
            if (scanner != null) {
                deferredWork.put(runId, deferred);
                if (retryEpoch.get() != observedEpoch
                        || outcome != Outcome.CAPACITY_UNAVAILABLE && reservation.wakePending.get()) {
                    deferredWork.remove(runId, deferred);
                }
            }
            reservedRuns.remove(runId, reservation);
            if (scanner != null) {
                if (outcome == Outcome.WORKSPACE_BUSY) {
                    activities.whenIdle(runId, () -> retryIdleWorkspace(runId, deferred));
                }
                requestScan(false);
            }
        }
        // STOPPING needs its control path immediately even if the scanner is delayed.
        DispatchableRun lastObserved = last;
        queue.findDispatchable(worker, runId).filter(next -> !next.equals(lastObserved))
                .ifPresent(next -> {
                    if (scanner == null || next.stage() == Stage.STOPPING) {
                        dispatch(next);
                    }
                });
    }

    private void retryIdleWorkspace(UUID runId, Deferred deferred) {
        if (deferredWork.remove(runId, deferred)) {
            requestScan(false);
        }
    }

    private static final class Reservation {
        private final AtomicBoolean wakePending = new AtomicBoolean();
    }

    private record Deferred(DispatchableRun work, Outcome reason, Reservation reservation) {}
}
