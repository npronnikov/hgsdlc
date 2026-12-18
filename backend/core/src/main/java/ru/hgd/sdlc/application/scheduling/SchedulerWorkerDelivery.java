package ru.hgd.sdlc.application.scheduling;

import java.util.Optional;
import java.util.UUID;

/** Exact-recipient transport. The durable invocation journal remains authoritative on delivery outcome. */
public interface SchedulerWorkerDelivery {
    Optional<UUID> readyIncarnation(String workerId);

    SchedulerDeliveryAttempt.Result execute(SchedulerTaskData task, SchedulerTarget target);

    SchedulerDeliveryAttempt.Result status(UUID invocationId, SchedulerTarget target);
}
