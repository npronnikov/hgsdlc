package ru.hgd.sdlc.application.scheduling;

import static ru.hgd.sdlc.application.scheduling.SchedulerDeliveryAttempt.Outcome.*;

/** The journal distinguishes delivery outcome from the domain result of an execution. */
public final class SchedulerHttpStatus {
    private SchedulerHttpStatus() {}

    public static SchedulerDeliveryAttempt.Result delivery(int status) {
        return switch (status) {
            case 200 -> new SchedulerDeliveryAttempt.Result(SUCCEEDED, status, null);
            case 202 -> new SchedulerDeliveryAttempt.Result(ACCEPTED, status, null);
            case 409 -> new SchedulerDeliveryAttempt.Result(DEFERRED, status, "STALE_WORKER_TARGET");
            case 429, 503 -> new SchedulerDeliveryAttempt.Result(DEFERRED, status, "WORKER_BUSY");
            case 404 -> new SchedulerDeliveryAttempt.Result(FAILED, status, "INVOCATION_NOT_FOUND");
            case 401, 403 -> new SchedulerDeliveryAttempt.Result(FAILED, status, "SCHEDULER_AUTH_REJECTED");
            default -> new SchedulerDeliveryAttempt.Result(UNKNOWN, status, "UNEXPECTED_WORKER_RESPONSE");
        };
    }
}
