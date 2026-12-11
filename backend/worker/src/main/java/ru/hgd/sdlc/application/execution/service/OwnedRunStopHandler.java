package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunStopProcessPort;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Processes Stop on the worker's control executor, independently of its Run slots. */
public final class OwnedRunStopHandler implements Consumer<RunWork> {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunStopHandler.class);

    private final Executor controlExecutor;
    private final RunStopProcessPort processes;
    private final AcpProcessLifecyclePort acp;
    private final OwnedRunStopFinalizer stops;
    private final Duration timeout;
    private final Predicate<RunWork> currentStop;
    private final Set<UUID> pending = ConcurrentHashMap.newKeySet();

    public OwnedRunStopHandler(Executor controlExecutor, RunStopProcessPort processes,
            AcpProcessLifecyclePort acp, OwnedRunStopFinalizer stops, Duration timeout) {
        this(controlExecutor, processes, acp, stops, timeout, work -> true);
    }

    public OwnedRunStopHandler(Executor controlExecutor, RunStopProcessPort processes,
            AcpProcessLifecyclePort acp, OwnedRunStopFinalizer stops, Duration timeout, Predicate<RunWork> currentStop) {
        this.currentStop = currentStop;
        this.controlExecutor = controlExecutor;
        this.processes = processes;
        this.acp = acp;
        this.stops = stops;
        this.timeout = timeout;
    }

    @Override
    public void accept(RunWork work) {
        if (!pending.add(work.runId())) {
            return;
        }
        try {
            controlExecutor.execute(() -> finish(work));
        } catch (RejectedExecutionException rejected) {
            pending.remove(work.runId());
            log.debug("Worker Stop for {} deferred to the next poll", work.runId());
        }
    }

    private void finish(RunWork work) {
        try {
            if (currentStop.test(work) && processes.stopAndConfirm(work, timeout)) {
                // ACP may still update its local marker and persisted process status during cleanup.
                acp.stop(work.runId(), "run cancelled");
                stops.finishStop(work);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            log.warn("Worker Stop for {} needs follow-up: {}", work.runId(), failure.getMessage());
        } finally {
            pending.remove(work.runId());
        }
    }
}
