package ru.hgd.sdlc.application.execution.result;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.UUID;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GateCommandStatusResult(UUID gateId, UUID runId, UUID commandId, String status,
                                      Instant acceptedAt, Instant finishedAt) {}
