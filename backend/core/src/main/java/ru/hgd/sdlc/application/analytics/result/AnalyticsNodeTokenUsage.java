package ru.hgd.sdlc.application.analytics.result;

import java.util.UUID;

public record AnalyticsNodeTokenUsage(UUID runId, String tokenUsageJson) {}
