package ru.hgd.sdlc.application.analytics.result;

import java.util.UUID;

public record AnalyticsInterventionCounts(UUID runId, long reworkCount, long completedTakeoverCount) {}
