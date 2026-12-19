package ru.hgd.sdlc.application.execution.result;

import java.util.Objects;

/** Confirmed outcome of a node step on its current ownership fence. */
public record StepResult(Kind kind, TickBoundary boundary) {
    public enum Kind {
        ROUTED, REVISITED, RETRY_QUEUED, FAILURE_RECORDED,
        GATE_DECISION_APPLIED, WAITING_FOR_GATE, WAITING_EXTERNAL_GATE,
        TERMINAL_HANDLED,

        /** No advance was confirmed by this call. Durable state may already have changed,
         * for example a clarification Gate can have committed before ACP stop failed. */
        NO_CONFIRMED_ADVANCE
    }

    public enum TickBoundary {
        CONTINUE_IF_DISPATCHABLE, END_TICK
    }

    public static final StepResult ROUTED = new StepResult(Kind.ROUTED, TickBoundary.CONTINUE_IF_DISPATCHABLE);
    public static final StepResult REVISITED = new StepResult(Kind.REVISITED, TickBoundary.CONTINUE_IF_DISPATCHABLE);
    public static final StepResult RETRY_QUEUED = new StepResult(Kind.RETRY_QUEUED, TickBoundary.CONTINUE_IF_DISPATCHABLE);
    public static final StepResult FAILURE_RECORDED = new StepResult(Kind.FAILURE_RECORDED, TickBoundary.CONTINUE_IF_DISPATCHABLE);
    public static final StepResult GATE_DECISION_APPLIED = new StepResult(Kind.GATE_DECISION_APPLIED, TickBoundary.CONTINUE_IF_DISPATCHABLE);
    public static final StepResult WAITING_FOR_GATE = new StepResult(Kind.WAITING_FOR_GATE, TickBoundary.END_TICK);
    public static final StepResult WAITING_EXTERNAL_GATE = new StepResult(Kind.WAITING_EXTERNAL_GATE, TickBoundary.END_TICK);
    public static final StepResult TERMINAL_HANDLED = new StepResult(Kind.TERMINAL_HANDLED, TickBoundary.END_TICK);
    public static final StepResult NO_CONFIRMED_ADVANCE = new StepResult(Kind.NO_CONFIRMED_ADVANCE, TickBoundary.END_TICK);

    public StepResult {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(boundary, "boundary");
        boolean valid = switch (kind) {
            case ROUTED, REVISITED, RETRY_QUEUED, GATE_DECISION_APPLIED -> boundary == TickBoundary.CONTINUE_IF_DISPATCHABLE;
            case WAITING_FOR_GATE, WAITING_EXTERNAL_GATE, TERMINAL_HANDLED, NO_CONFIRMED_ADVANCE -> boundary == TickBoundary.END_TICK;
            case FAILURE_RECORDED -> true;
        };
        if (!valid) {
            throw new IllegalArgumentException(kind + " cannot use tick boundary " + boundary);
        }
    }

    public boolean confirmedAdvance() {
        return kind != Kind.NO_CONFIRMED_ADVANCE;
    }

    /** A Gate may record a failure after the tick's waiting boundary has been established. */
    public StepResult withFailureBoundary(TickBoundary failureBoundary) {
        Objects.requireNonNull(failureBoundary, "failureBoundary");
        return kind == Kind.FAILURE_RECORDED ? new StepResult(kind, failureBoundary) : this;
    }

    public static StepResult confirmed(boolean applied, StepResult result) {
        Objects.requireNonNull(result, "result");
        return applied ? result : NO_CONFIRMED_ADVANCE;
    }
}
