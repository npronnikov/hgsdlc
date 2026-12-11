package ru.hgd.sdlc.domain.execution;

public enum RunStopReason {
    WORKER_OPERATOR_SHUTDOWN("Worker stopped by operator");

    private final String message;

    RunStopReason(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
