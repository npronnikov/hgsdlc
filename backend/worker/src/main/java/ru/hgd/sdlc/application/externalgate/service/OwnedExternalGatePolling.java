package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RequiredArgsConstructor
public final class OwnedExternalGatePolling {
    private static final Logger log = LoggerFactory.getLogger(OwnedExternalGatePolling.class);
    private static final int PAGE_SIZE = 100;

    private final WorkerRegistrationSession session;
    private final RunWorkerQueueRepository queue;
    private final RunActivityRegistry activities;
    private final OwnedExternalGateWorker gates;
    private final OwnedRunDispatcher dispatcher;

    private volatile UUID scheduledCursor;

    /** One bounded page per invocation. Resume at the following Run to avoid starvation of later IDs. */
    public void pollScheduled() {
        var start = scheduledCursor;
        scheduledCursor = pollPage(start, true);
    }

    public void pollDue() {
        UUID after = null;
        do {
            after = pollPage(after, false);
        } while (after != null);
    }

    private UUID pollPage(UUID after, boolean bounded) {
        long started = System.nanoTime();
        if (!session.acceptsWork() || !activities.admitsNewWork()) return null;
        var page = queue.findOwnedDueExternalGatePolls(session.identity(), after, PAGE_SIZE);
        for (RunWork work : page) {
            WorkerSchedulerFence.nextItem();
            if (Thread.currentThread().isInterrupted() || !session.acceptsWork() || !activities.admitsNewWork()) {
                return null;
            }
            try {
                try (var writer = activities.enterWhenIdle(work.runId())) {
                    gates.poll(work);
                }
                dispatcher.wake(work.runId());
            } catch (RunActivityRegistry.RunStoppingException ignored) {
                // This Run stopped or is busy. The next scan reads its current state.
            } catch (SchedulerLeaseLostException stale) {
                throw stale;
            } catch (RuntimeException failure) {
                log.warn("External Gate polling failed for Run {}", work.runId(), failure);
            }
            after = work.runId();
            if (bounded && System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(20)) return after;
        }
        return page.size() < PAGE_SIZE ? null : after;
    }
}
