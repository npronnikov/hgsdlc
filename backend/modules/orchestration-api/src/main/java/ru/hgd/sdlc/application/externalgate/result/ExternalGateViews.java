package ru.hgd.sdlc.application.externalgate.result;

import java.time.Instant;
import java.util.UUID;

public final class ExternalGateViews {
    private ExternalGateViews() {}

    public record ExecutionView(UUID id, UUID runId, String nodeId, String adapterId, String providerType,
                                String completionMode, String status, Instant deadlineAt, String externalPhase,
                                String externalLocator, int pollCount, String route, String errorCode,
                                Instant startedAt, Instant finishedAt, String stepSummaryJson) {}

    public record ExchangeView(UUID id, int sequenceNo, String direction, String exchangeType, int duplicateCount,
                               String requestMethod, String requestUrl, String requestHeadersJson, String requestBody,
                               Integer responseCode, String responseBody, String observation, String errorCode,
                               Long durationMs, Instant createdAt) {}
}
