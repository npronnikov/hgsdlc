package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;

import java.util.UUID;

@RequiredArgsConstructor
public final class OwnedExternalGatePolling {
    private static final Logger log = LoggerFactory.getLogger(OwnedExternalGatePolling.class);
    private static final int PAGE_SIZE = 100;

    private final WorkerRegistrationSession session;
    private final RunWorkerQueueRepository queue;
    private final RunActivityRegistry activities;
    private final OwnedExternalGateWorker gates;
    private final OwnedRunDispatcher dispatcher;

    public void pollDue() {
        UUID after = null;
        while (session.acceptsWork() && activities.admitsNewWork()) {
            var page = queue.findOwnedDueExternalGatePolls(session.identity(), after, PAGE_SIZE);
            for (RunWork work : page) {
                if (Thread.currentThread().isInterrupted() || !session.acceptsWork() || !activities.admitsNewWork()) return;
                try {
                    try (var writer = activities.enterWhenIdle(work.runId())) {
                        gates.poll(work);
                    }
                    dispatcher.wake(work.runId());
                } catch (RunActivityRegistry.RunStoppingException ignored) {
                    // This Run stopped or is busy. The next scan reads its current state.
                } catch (RuntimeException failure) {
                    log.warn("External Gate polling failed for Run {}", work.runId(), failure);
                }
                after = work.runId();
            }
            if (page.size() < PAGE_SIZE) return;
        }
    }
}
