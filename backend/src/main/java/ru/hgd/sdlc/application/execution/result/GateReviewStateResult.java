package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Immutable command response; receipts retain these original snapshots after later mutations. */
public record GateReviewStateResult(
        UUID gateId, UUID runId, GateStatus phase, long gateVersion, TeamRole assigneeRole,
        Cycle cycle, List<Slot> slots
) {
    public GateReviewStateResult { slots = List.copyOf(slots); }

    public record Cycle(UUID id, GateReviewVerdict initialVerdict, String initialDecisionPayloadJson,
            UUID initiatedByUserId, String initiatedByUsername, GateReviewCycleStatus status,
            Instant startedAt, Instant completedAt, long version) {}

    public record Slot(UUID id, TeamRole reviewerRole, UUID reviewerUserId, String reviewerUsername,
            GateReviewSlotStatus status, String decisionComment, Instant claimedAt, Instant decidedAt,
            long version) {}
}
