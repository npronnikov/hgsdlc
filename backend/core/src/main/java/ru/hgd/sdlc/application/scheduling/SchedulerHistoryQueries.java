package ru.hgd.sdlc.application.scheduling;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Compact, paginated journal reads, for the Control Plane administrator. */
public interface SchedulerHistoryQueries {
    List<SchedulerExecution> executions(Filter filter);

    List<SchedulerDeliveryAttempt> deliveries(UUID invocationId, int offset, int limit);

    Optional<SchedulerExecution> latestCompletedExecution(SchedulerJobName job, String instanceId);

    Optional<SchedulerDeliveryAttempt> latestDelivery(UUID invocationId);

    record Filter(SchedulerJobName job, String workerId, SchedulerExecutionState state, int offset, int limit) {
        public Filter {
            pagination(offset, limit);
        }
    }

    static void pagination(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 500) throw new IllegalArgumentException("Invalid scheduler history page");
    }
}
