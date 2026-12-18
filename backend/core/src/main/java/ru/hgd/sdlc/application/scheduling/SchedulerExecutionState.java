package ru.hgd.sdlc.application.scheduling;

public enum SchedulerExecutionState {
    PENDING, RUNNING, SUCCEEDED, DEFERRED, FAILED;

    public boolean terminal() {
        return this == SUCCEEDED || this == DEFERRED || this == FAILED;
    }
}
