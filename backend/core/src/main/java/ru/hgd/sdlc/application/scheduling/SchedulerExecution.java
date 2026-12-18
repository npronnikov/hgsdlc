package ru.hgd.sdlc.application.scheduling;

import java.time.Instant;
import java.util.UUID;

public record SchedulerExecution(SchedulerTaskData task, SchedulerTarget target, SchedulerExecutionState state,
                                 int attemptGeneration, Instant startedAt, Instant lastHeartbeatAt,
                                 Instant leaseExpiresAt, Instant finishedAt, SchedulerJobResult result,
                                 Instant advancedAt) {
    public record Lease(UUID invocationId, SchedulerTarget target, int generation) {
        public Lease {
            if (invocationId == null || target == null || !target.bound() || generation <= 0) {
                throw new IllegalArgumentException("Invalid scheduler execution lease");
            }
        }
    }

    public record Claim(SchedulerExecution execution, Lease lease) {
        /** Only the newly accepted attempt receives the fencing token. */
        public boolean accepted() {
            return lease != null;
        }
    }
}
