package ru.hgd.sdlc.application.analytics.result;

import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import java.time.Instant;
import java.util.UUID;

/** Lightweight read model: excludes run environment, prompts and workspace secrets. */
public record AnalyticsRun(UUID id, UUID projectId, String username, String flow, RunStatus status,
                           Instant startedAt, Instant finishedAt, String tokenUsageJson, String errorCode,
                           RunLaunchSource launchSource, UUID scheduleId) {
    public boolean automated() {
        // Historical scheduled runs were backfilled as RUN_CONSOLE when launch_source was introduced.
        return scheduleId != null || launchSource == RunLaunchSource.SCHEDULE || launchSource == RunLaunchSource.EXTERNAL_API;
    }
}
