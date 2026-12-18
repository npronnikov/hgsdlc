package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.UUID;
import java.util.Map;
import java.util.List;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;

/** Current selected-gate view. Command receipts continue to hold only their original acknowledgment. */
public record GateReviewReadResult(Gate gate, GateReviewStateViewResult state, FinalDecision finalDecision,
        Permissions permissions, CommentSummary commentSummary, List<RoleCandidate> roleCandidates,
        List<TeamRole> assigneeRoles, boolean reworkResumeAvailable) {
    public GateReviewReadResult {
        roleCandidates = List.copyOf(roleCandidates);
        assigneeRoles = List.copyOf(assigneeRoles);
    }
    public record RoleCandidate(UUID userId, TeamRole role, String username, String displayName) {}
    public record Gate(UUID id, UUID runId, String nodeId, UUID nodeExecutionId, GateKind gateKind,
            GateStatus status, TeamRole assigneeRole, Instant openedAt, Instant closedAt, long resourceVersion) {}
    public record FinalDecision(GateReviewVerdict verdict, String actorType, String actorId,
            Instant decidedAt, Map<String, Object> payload, String actorDisplayName) {
        public FinalDecision { payload = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(payload)); }
    }
    public record Permissions(boolean canApprove, boolean canRework, boolean canStartReview,
            boolean canComment, boolean canReviewDecide, boolean canTakeover,
            TeamRole reviewerRole, UUID reviewerSlotId, Long reviewerSlotVersion) {}
    public record CommentSummary(long count, Instant latestCreatedAt) {}
}
