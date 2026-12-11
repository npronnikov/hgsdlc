package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Frozen input to the existing executor, persisted before any external side effect. */
public record GateFinalizationIntent(UUID gateId, GateStatus originPhase, GateReviewVerdict verdict,
        String commandJson, String reworkCommandJson, String instruction, List<UUID> includedCommentIds,
        GateDecisionExecution execution,
        long runVersion, long nodeExecutionVersion, RevisitWorkspaceService.RevisitCheckpoint checkpoint, Instant reservedAt,
        GateCommitIdentityResolver.ApprovalIdentity approvalIdentity) {
    public static final String PAYLOAD_KEY = HumanApprovalContract.FINALIZATION_INTENT_KEY;
    public GateFinalizationIntent { includedCommentIds = List.copyOf(includedCommentIds); }
}
