package ru.hgd.sdlc.application.scheduling;

/** Current retention of completed scheduler history, in days. */
@FunctionalInterface
public interface SchedulerHistoryRetentionPolicy {
    int retentionDays();
}
