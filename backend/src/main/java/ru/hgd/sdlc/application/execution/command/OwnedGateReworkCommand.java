package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import ru.hgd.sdlc.application.execution.service.GateReworkInstructionService.FrozenDiscussion;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;

import java.time.Instant;
import java.util.UUID;

/** Durable rework input, with discussion and checkpoint evidence selected before owner I/O. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OwnedGateReworkCommand(
        int schemaVersion, UUID commandId, String kind, String status, UUID runId, UUID gateId, UUID attemptId,
        long expectedRunVersion, long expectedGateVersion, long expectedAttemptVersion, UUID actorId,
        String actorUsername, Instant acceptedAt, String targetNodeId, String expectedDiscussionVersion,
        ReworkGateCommand request, ReworkGateCommand effectiveRequest, FrozenDiscussion discussion,
        RevisitCheckpoint checkpoint, String targetAgentSessionId, String runSessionId,
        @JsonInclude(JsonInclude.Include.NON_NULL) GateReviewVerdict verdict,
        @JsonInclude(JsonInclude.Include.NON_NULL) GateDecisionExecution reviewExecution
) {}
