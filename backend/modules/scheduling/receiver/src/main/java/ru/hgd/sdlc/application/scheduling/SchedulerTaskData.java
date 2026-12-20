package ru.hgd.sdlc.application.scheduling;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** JSON persisted alongside the next db-scheduler execution. Revival retains this business invocation. */
public record SchedulerTaskData(int version, String jobName, String instanceId, UUID invocationId,
                                Instant scheduledFor, String appliedCron) {
    public SchedulerTaskData(int version, String jobName, String instanceId, UUID invocationId, Instant scheduledFor) {
        this(version, jobName, instanceId, invocationId, scheduledFor, null);
    }
    public SchedulerTaskData {
        if (version != 1) {
            throw new IllegalArgumentException("Unsupported scheduled task data version: " + version);
        }
        SchedulerJobName job = SchedulerJobName.of(jobName);
        Objects.requireNonNull(instanceId, "instanceId");
        String workerId = instanceId.startsWith(SchedulerJobName.WORKER_PREFIX)
                ? instanceId.substring(SchedulerJobName.WORKER_PREFIX.length()) : null;
        if (!job.instanceId(workerId).equals(instanceId)) {
            throw new IllegalArgumentException("Invalid instance for scheduled job " + jobName);
        }
        Objects.requireNonNull(invocationId, "invocationId");
        scheduledFor = Objects.requireNonNull(scheduledFor, "scheduledFor").truncatedTo(ChronoUnit.MICROS);
    }

    public static SchedulerTaskData create(SchedulerJobName job, String workerId, Instant due) {
        return new SchedulerTaskData(1, job.id(), job.instanceId(workerId), UUID.randomUUID(), due);
    }

    public static SchedulerTaskData create(SchedulerJobName job, String workerId, Instant due, String appliedCron) {
        return new SchedulerTaskData(1, job.id(), job.instanceId(workerId), UUID.randomUUID(), due, appliedCron);
    }

    public SchedulerJobName job() {
        return SchedulerJobName.of(jobName);
    }

    public String workerId() {
        return job().scope() == SchedulerJobName.Scope.WORKER
                ? instanceId.substring(SchedulerJobName.WORKER_PREFIX.length()) : null;
    }
}
