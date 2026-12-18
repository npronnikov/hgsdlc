package ru.hgd.sdlc.application.scheduling;

/** A generation that no longer owns execution must stop mutating business state. */
public final class SchedulerLeaseLostException extends RuntimeException {
    public SchedulerLeaseLostException() {
        super("Scheduler execution lease is no longer valid");
    }
}
