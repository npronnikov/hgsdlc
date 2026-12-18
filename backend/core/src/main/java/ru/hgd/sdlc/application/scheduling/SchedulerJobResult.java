package ru.hgd.sdlc.application.scheduling;

import java.util.Objects;
import java.util.regex.Pattern;

/** Only compact counters and stable error codes can be stored or sent by a scheduler receiver. */
public record SchedulerJobResult(SchedulerExecutionState state, String code, Summary summary) {
    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{1,80}");

    public SchedulerJobResult {
        Objects.requireNonNull(state);
        if (!state.terminal()) {
            throw new IllegalArgumentException("Scheduler result must be terminal");
        }
        requireSafeCode(code);
        Objects.requireNonNull(summary);
    }

    public static SchedulerJobResult succeeded(Summary summary) {
        return new SchedulerJobResult(SchedulerExecutionState.SUCCEEDED, "OK", summary);
    }

    public static SchedulerJobResult deferred(String code) {
        return new SchedulerJobResult(SchedulerExecutionState.DEFERRED, code, Summary.EMPTY);
    }

    public static SchedulerJobResult failed(String code) {
        return new SchedulerJobResult(SchedulerExecutionState.FAILED, code, Summary.EMPTY);
    }

    static void requireSafeCode(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("Scheduler result requires a stable code");
        }
    }

    public record Summary(long processed, long created, long skipped, long failed) {
        public static final Summary EMPTY = new Summary(0, 0, 0, 0);

        public Summary {
            if (processed < 0 || created < 0 || skipped < 0 || failed < 0) {
                throw new IllegalArgumentException("Scheduler counters cannot be negative");
            }
        }
    }
}
