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
    private final ConcurrentMap<UUID, Object> reservedRuns = new ConcurrentHashMap<>();

    public OwnedRunDispatcher(Identity worker, RunWorkerQueueRepository queue, BooleanSupplier admittingWork,
            Executor executor, Consumer<DispatchableRun> advance, Consumer<RunWork> signalStop) {
        this(worker, queue, admittingWork, executor, advance, signalStop, new RunActivityRegistry());
    }

    public OwnedRunDispatcher(Identity worker, RunWorkerQueueRepository queue, BooleanSupplier admittingWork,
            Executor executor, Consumer<DispatchableRun> advance, Consumer<RunWork> signalStop,
            RunActivityRegistry activities) {
        this.activities = activities;
        this.worker = worker;
        this.queue = queue;
        this.admittingWork = admittingWork;
        this.executor = executor;
        this.advance = advance;
        this.signalStop = signalStop;
    }

    /** Rejects a signal addressed to a different generation before checking the queue. */
    public boolean wake(Identity destination, UUID runId) {
        if (!worker.equals(destination)) {
            return false;
        }
        wake(runId);
        return true;
    }

    @Override
    public void wake(UUID runId) {
        queue.findDispatchable(worker, runId).ifPresent(this::dispatch);
    }

    public void poll(int pageSize) {
        DueRun cursor = null;
        while (true) {
            var page = queue.findDueOwned(worker.workerId(), cursor, pageSize);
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
        if (!admittingWork.getAsBoolean()) {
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
        try (var writer = activities.enterWriter(runId)) {
            queue.findDispatchable(worker, runId)
                    .filter(scheduled::equals)
                    .filter(ignored -> admittingWork.getAsBoolean())
                    .ifPresent(advance);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            log.debug("Worker skipped revoked work for run {}", runId);
        } finally {
            // The execution handler keeps ownership until its writers have stopped.
            reservedRuns.remove(runId, reservation);
        }
        queue.findDispatchable(worker, runId)
                .filter(next -> !next.equals(scheduled))
                .ifPresent(this::dispatch);
    }
}
