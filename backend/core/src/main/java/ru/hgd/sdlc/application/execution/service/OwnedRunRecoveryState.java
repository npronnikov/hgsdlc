package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.execution.RunStatus;

public interface OwnedRunRecoveryState {
    boolean releaseOwnedRetryReservation(RunWork work);

    boolean reconcileInterruptedOwnedExecution(RunWork work, RunStatus interruptedStatus);

    void reconcileShutdownOwnedExecution(RunWork work);
}
