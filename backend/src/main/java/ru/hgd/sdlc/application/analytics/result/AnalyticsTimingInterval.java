package ru.hgd.sdlc.application.analytics.result;

import java.time.Instant;
import java.util.UUID;

/** A measured execution or wait interval used by the analytics read model. */
public record AnalyticsTimingInterval(UUID runId, Instant startedAt, Instant finishedAt, Long activeMillis) {
    public AnalyticsTimingInterval(UUID runId, Instant startedAt, Instant finishedAt) {
        this(runId, startedAt, finishedAt, null);
    }
}
