package ru.hgd.sdlc.application.execution.result;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.UUID;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AcceptedGateReply(UUID gateId, UUID runId, UUID commandId, String status, long resourceVersion,
                                String nextRunStatus, String transition) {}
