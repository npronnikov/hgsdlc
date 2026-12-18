package ru.hgd.sdlc.application.scheduling;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public interface SchedulerInvocationJournal {
    SchedulerExecution createOrRead(SchedulerTaskData task);

    Optional<SchedulerExecution> find(UUID invocationId);

    /** Binds a pending worker invocation once. An incarnation must never change on a retry. */
    SchedulerExecution bindTarget(UUID invocationId, SchedulerTarget target);

    SchedulerExecution.Claim claim(UUID invocationId, SchedulerTarget expectedTarget, Duration leaseDuration);

    void release(SchedulerExecution.Lease lease);

    boolean hasActiveLease(UUID invocationId);

    boolean heartbeat(SchedulerExecution.Lease lease, Duration leaseDuration);

    /** Execute a short business transaction while holding and validating the journal generation. No I/O. */
    <T> T inFence(SchedulerExecution.Lease lease, Supplier<T> transaction);

    SchedulerExecution complete(SchedulerExecution.Lease lease, SchedulerJobResult result);

    /** Return the existing result or terminalize an unaccepted/expired invocation. Never overwrite live work. */
    SchedulerExecution finishWithoutActiveLease(UUID invocationId, SchedulerJobResult result);

    /** Called only after the engine successfully persists the following task. */
    void markAdvanced(UUID invocationId);

    /** Repair the advancement marker after observing a durably persisted later task for the instance. */
    void markSuperseded(SchedulerTaskData persistedTask);

    int pruneHistory(Instant olderThan, int limit);

    SchedulerDeliveryAttempt beginDelivery(UUID invocationId, SchedulerDeliveryAttempt.Action action,
                                           SchedulerTarget target, UUID runId);

    boolean hasPendingWake(UUID invocationId, UUID runId, SchedulerTarget target);

    int countDeliveries(UUID invocationId, SchedulerDeliveryAttempt.Action action);

    SchedulerDeliveryAttempt completeDelivery(UUID attemptId, SchedulerDeliveryAttempt.Result result);
}
