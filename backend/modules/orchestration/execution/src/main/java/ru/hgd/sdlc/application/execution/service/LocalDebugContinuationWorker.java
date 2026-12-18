package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Optional;
import java.util.UUID;

public class LocalDebugContinuationWorker {
    private static final Logger log = LoggerFactory.getLogger(LocalDebugContinuationWorker.class);

    private final WorkerRegistrationSession registration;
    private final RunWorkerQueueRepository queue;
    private final RunActivityRegistry activities;
    private final OwnedRunDispatcher dispatcher;

    public LocalDebugContinuationWorker(WorkerRegistrationSession registration, RunWorkerQueueRepository queue,
            RunActivityRegistry activities, OwnedRunDispatcher dispatcher) {
        this.registration = registration;
        this.queue = queue;
        this.activities = activities;
        this.dispatcher = dispatcher;
    }

    OwnedRun requireOwnedRun(UUID runId) {
        return findOwnedRun(runId)
                .orElseThrow(() -> new RunWorkerUnavailableException("The assigned Run worker is unavailable"));
    }

    RunActivityRegistry.Permit enterWriter(OwnedRun owned) {
        UUID runId = owned.fence().runId();
        return owned.status() == RunStatus.CANCELLED
                ? activities.enterAfterCancellation(runId, () -> findOwnedRun(runId).filter(owned::equals).isPresent())
                : activities.enterWhenIdle(runId);
    }

    void wake(UUID runId) {
        try {
            dispatcher.wake(registration.identity(), runId);
        } catch (RuntimeException failure) {
            log.warn("Could not wake Run {} after debug continuation", runId, failure);
        }
    }

    private Optional<OwnedRun> findOwnedRun(UUID runId) {
        return registration.canAccessOwnedWorkspace() ? queue.findOwnedRun(registration.identity(), runId) : Optional.empty();
    }
}
