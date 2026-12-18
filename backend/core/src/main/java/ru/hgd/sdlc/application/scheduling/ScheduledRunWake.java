package ru.hgd.sdlc.application.scheduling;

import java.util.UUID;

/** Signals the owner of an already committed Run created by a calendar invocation. */
public interface ScheduledRunWake {
    void wakeAfterCommit(UUID invocationId, UUID runId);
}
