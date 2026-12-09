package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver.ApprovalIdentity;

import java.time.Instant;
import java.util.UUID;

/** Approval instructions and identity captured before the worker touches the repository. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OwnedGateApprovalCommand(
        int schemaVersion, UUID commandId, String kind, String status, UUID runId, UUID gateId, UUID attemptId,
        long expectedRunVersion, long expectedGateVersion, long expectedAttemptVersion, UUID actorId,
        String actorUsername, Instant acceptedAt, String targetNodeId, ApproveGateCommand request,
        ApprovalIdentity approvalIdentity, JsonNode reviewBaseHeadShas
) {}
