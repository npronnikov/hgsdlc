package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRunControlService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

final class LocalRunOwnerLifecycle implements RunOwnerLifecycle {
    private final WorkerRegistrationSession registration;
    private final RunWorkerQueueRepository queue;
    private final WorkerRunControlService controls;

    LocalRunOwnerLifecycle(WorkerRegistrationSession registration, RunWorkerQueueRepository queue,
            WorkerRunControlService controls) {
        this.registration = registration;
        this.queue = queue;
        this.controls = controls;
    }

    @Override
    public void retry(UUID runId, long version, User user, String authorization) {
        controls.retry(requireOwned(runId), version, user);
    }

    @Override
    public void recover(UUID runId, long version, User user, String authorization) {
        controls.recover(requireOwned(runId), version, user);
    }

    @Override
    public void resume(UUID runId, long version, User user, String authorization) {
        if (!controls.resume(requireOwned(runId), version, user)) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
    }

    @Override
    public void retryPublish(UUID runId, long version, User user, String authorization) {
        controls.retryPublish(requireOwned(runId), version, user);
    }

    private OwnedRun requireOwned(UUID runId) {
        if (registration.canAccessOwnedWorkspace()) {
            return queue.findOwnedRun(registration.identity(), runId)
                    .orElseThrow(() -> new RunWorkerUnavailableException("The assigned Run worker is unavailable"));
        }
        throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
    }
}
