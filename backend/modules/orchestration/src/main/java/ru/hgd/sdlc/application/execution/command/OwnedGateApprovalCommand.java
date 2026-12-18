package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver.ApprovalIdentity;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Approval instructions and identity captured before the worker touches the repository. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OwnedGateApprovalCommand(
        int schemaVersion, UUID commandId, String kind, String status, UUID runId, UUID gateId, UUID attemptId,
        long expectedRunVersion, long expectedGateVersion, long expectedAttemptVersion, UUID actorId,
        String actorUsername, Instant acceptedAt, String targetNodeId, ApproveGateCommand request,
        ApprovalIdentity approvalIdentity, Map<String, String> reviewBaseHeadShas, Map<String, String> reviewTreeShas,
        @JsonInclude(JsonInclude.Include.NON_NULL) GateReviewVerdict verdict,
        @JsonInclude(JsonInclude.Include.NON_NULL) GateDecisionExecution reviewExecution
) {
    public static final String REVIEW_HEAD_SHAS = "review_head_shas";
    public static final String REVIEW_TREE_SHAS = "review_tree_shas";
}
