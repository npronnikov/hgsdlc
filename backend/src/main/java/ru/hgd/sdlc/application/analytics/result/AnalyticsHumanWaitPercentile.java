package ru.hgd.sdlc.application.analytics.result;

import java.util.UUID;

public record AnalyticsHumanWaitPercentile(String scopeKind, UUID teamId, String username, Double value) {}
