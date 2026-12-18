package ru.hgd.sdlc.application.scheduling;

import java.util.UUID;

@FunctionalInterface
public interface SchedulerWorkerAdmission {
    /** Lock the exact READY incarnation in the caller's transaction, after the invocation row is locked. */
    boolean lockReady(String workerId, UUID incarnationId);
}
