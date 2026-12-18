package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Owner registration and settings supplied by orchestration and role composition. */
public interface WorkerMetricBindings {
    boolean workerScoped();
    Optional<Owner> localOwner();
    Duration heartbeatTimeout();
    /** Lock and verify the current owner. The transaction holds the registration until sample commit. */
    Optional<Instant> lockSampleOwner(Owner owner);
    boolean lockRetentionLeader();
    String legacyHistoryOwner();
    Worker withRecovery(Worker worker);

    record Owner(String workerId, UUID incarnationId) {}
}
