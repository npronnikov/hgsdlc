package ru.hgd.sdlc.application.scheduling;

import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Public Control Plane read contract for the effective scheduler and its durable journal. */
public interface SchedulerDiagnosticsQuery {
    Snapshot snapshot();

    enum Status { SCHEDULED, RUNNING, DEFERRED, FAILED, OFFLINE }

    record Snapshot(boolean running, boolean databaseAvailable, Instant observedAt,
                           Instant lastSuccessfulReadAt, List<Schedule> entries) {}

    /** All nested journal records contain only IDs, timestamps, state, stable codes and compact counters. */
    record Schedule(String jobName, String instanceId, SchedulerJobName.Scope targetKind, String workerId,
                           UUID incarnationId, Timing timing, Status status, Instant nextExecution,
                           long overdueMillis, boolean picked, String pickedBy, Instant lastSuccess,
                           Instant lastFailure, int consecutiveFailures, SchedulerExecution currentExecution,
                           SchedulerExecution lastExecution, SchedulerDeliveryAttempt latestDelivery) {}
}
