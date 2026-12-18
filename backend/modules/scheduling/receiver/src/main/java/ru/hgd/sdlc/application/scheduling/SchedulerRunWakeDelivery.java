package ru.hgd.sdlc.application.scheduling;

import java.util.UUID;

/** System-only wake transport, separate from the user-authenticated Run wake. */
public interface SchedulerRunWakeDelivery {
    SchedulerDeliveryAttempt.Result wake(UUID invocationId, UUID runId, SchedulerTarget target);
}
