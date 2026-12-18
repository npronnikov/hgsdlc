package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

public interface WorkerRunRecovery {
    boolean reconcileBeforeReady(Identity worker);

    void reconcileAfterShutdown(Identity worker);
}
