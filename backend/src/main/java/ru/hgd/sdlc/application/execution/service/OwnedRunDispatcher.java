package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.RunWork;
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
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class OwnedRunDispatcher implements RunWorkerAdapter {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunDispatcher.class);

    private final Identity worker;
    private final RunWorkerQueueRepository queue;
    private final BooleanSupplier admittingWork;
    private final Executor executor;
    private final Consumer<DispatchableRun> advance;
    private final Consumer<RunWork> signalStop;
    private final RunActivityRegistry activities;
    private final BiPredicate<RunWork, RunWork> continueSection;
    private final ConcurrentMap<UUID, Object> reservedRuns = new ConcurrentHashMap<>();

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
            RunActivityRegistry activities, BiPredicate<RunWork, RunWork> continueSection) {
        this.activities = activities;
        this.continueSection = continueSection;
        this.worker = worker;
        this.queue = queue;
        this.admittingWork = admittingWork;
        this.executor = executor;
        this.advance = advance;
        this.signalStop = signalStop;
    }

    /** Accepts a signal for the current generation and a Run assigned to this worker. */
    public boolean wake(Identity destination, UUID runId) {
        if (!worker.equals(destination)) {
            return false;
        }
        var pending = queue.findDispatchable(worker, runId);
        if (pending.isPresent()) {
            dispatch(pending.get());
            return true;
        }
        return queue.findOwnedRun(worker, runId).isPresent();
    }

    @Override
    public void wake(UUID runId) {
        queue.findDispatchable(worker, runId).ifPresent(this::dispatch);
    }

    public void poll(int pageSize) {
        poll(pageSize, false);
    }

    public void pollExternalGates(int pageSize) {
        if (admittingWork.getAsBoolean() && activities.admitsNewWork()) {
            poll(pageSize, true);
        }
    }

    private void poll(int pageSize, boolean externalGateOnly) {
        DueRun cursor = null;
        while (true) {
            var page = externalGateOnly
                    ? queue.findDueOwnedExternalGates(worker.workerId(), cursor, pageSize)
                    : queue.findDueOwned(worker.workerId(), cursor, pageSize);
            page.forEach(run -> wake(run.runId()));
            if (page.size() < pageSize) {
                return;
            }
            cursor = page.getLast();
        }
    }

    private void dispatch(DispatchableRun run) {
        RunWork fence = run.fence();
        if (run.stage() == Stage.STOPPING) {
            signalStop.accept(fence);
            return;
        }
        if (!admittingWork.getAsBoolean() || !activities.admitsNewWork()) {
            return;
        }

        UUID runId = fence.runId();
        Object reservation = new Object();
        if (reservedRuns.putIfAbsent(runId, reservation) != null) {
            return;
        }
        try {
            executor.execute(() -> drive(run, reservation));
        } catch (RejectedExecutionException rejected) {
            reservedRuns.remove(runId, reservation);
            log.debug("Worker executor rejected run {} on {}", runId, worker.workerId());
        }
    }

    private void drive(DispatchableRun scheduled, Object reservation) {
        UUID runId = scheduled.fence().runId();
        DispatchableRun last = scheduled;
        try (var writer = activities.enterWriter(runId)) {
            DispatchableRun current = scheduled;
            while (admittingWork.getAsBoolean()
                    && queue.findDispatchable(worker, runId).filter(current::equals).isPresent()
                    && activities.admitsNewWork()) {
                last = current;
                advance.accept(current);
                if (continueSection == null || current.stage() != Stage.QUEUED) {
                    break;
                }
                var next = queue.findDispatchable(worker, runId).orElse(null);
                if (next == null || next.stage() != Stage.QUEUED || current.equals(next)
                        || !continueSection.test(current.fence(), next.fence())) {
                    break;
                }
                current = next;
            }
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            log.debug("Worker skipped revoked work for run {}", runId);
        } finally {
            // The execution handler keeps ownership until its writers have stopped.
            reservedRuns.remove(runId, reservation);
        }
        DispatchableRun lastObserved = last;
        queue.findDispatchable(worker, runId)
                .filter(next -> !next.equals(lastObserved))
                .ifPresent(this::dispatch);
    }
}
