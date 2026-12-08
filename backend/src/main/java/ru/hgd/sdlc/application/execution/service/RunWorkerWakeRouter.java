package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender;

import java.util.UUID;

public class RunWorkerWakeRouter implements RunWorkerAdapter {
    private static final Logger log = LoggerFactory.getLogger(RunWorkerWakeRouter.class);

    private final RunWorkerQueueRepository queue;
    private final WorkerRouteDirectory routes;
    private final WorkerWakeSender transport;

    public RunWorkerWakeRouter(RunWorkerQueueRepository queue, WorkerRouteDirectory routes, WorkerWakeSender transport) {
        this.queue = queue;
        this.routes = routes;
        this.transport = transport;
    }

    /** The caller already committed; suspend the resources still bound by Spring's afterCommit callback. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void wake(UUID runId) {
        try {
            queue.findOwner(runId).flatMap(routes::lookup)
                    .filter(route -> route.state() == State.READY || route.state() == State.DRAINING)
                    .ifPresent(destination -> deliver(destination, runId));
        } catch (DataAccessException failure) {
            log.warn("Worker wake deferred for run {} because routing data could not be read ({})",
                    runId, failure.getClass().getSimpleName());
        }
    }

    private void deliver(Route destination, UUID runId) {
        var outcome = transport.send(destination, runId);
        if (outcome == WorkerWakeSender.Outcome.STALE_INCARNATION) {
            // Refresh for the next signal. Durable work remains visible to polling.
            routes.refreshAfterMismatch(destination.identity());
        } else if (outcome == WorkerWakeSender.Outcome.UNAVAILABLE) {
            log.debug("Worker wake deferred for run {} on {}", runId, destination.identity().workerId());
        }
    }
}
