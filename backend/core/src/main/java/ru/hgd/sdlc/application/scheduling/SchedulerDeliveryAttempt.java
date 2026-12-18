package ru.hgd.sdlc.application.scheduling;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Compact delivery evidence; request bodies, credentials, response bodies and URLs are forbidden. */
public record SchedulerDeliveryAttempt(UUID id, UUID invocationId, Action action, SchedulerTarget target,
                                       UUID runId, Instant sentAt, Instant responseAt, Outcome outcome,
                                       Integer httpStatus, String errorCode) {
    public enum Action { EXECUTE, STATUS, WAKE }
    public enum Outcome { PENDING, ACCEPTED, SUCCEEDED, DEFERRED, FAILED, UNKNOWN }

    public record Result(Outcome outcome, Integer httpStatus, String errorCode) {
        public Result {
            Objects.requireNonNull(outcome);
            if (outcome == Outcome.PENDING) {
                throw new IllegalArgumentException("Delivery result must be final");
            }
            if (httpStatus != null && (httpStatus < 100 || httpStatus > 599)) {
                throw new IllegalArgumentException("Invalid delivery HTTP status");
            }
            if (errorCode != null) {
                SchedulerJobResult.requireSafeCode(errorCode);
            }
        }
    }
}
