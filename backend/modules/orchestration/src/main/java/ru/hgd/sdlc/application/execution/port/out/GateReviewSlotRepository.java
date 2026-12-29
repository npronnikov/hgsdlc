package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateReviewSlotRepository {
    record PendingReviewer(TeamRole reviewerRole, UUID reviewerUserId) {}

    List<PendingReviewer> findPendingReviewersByGateId(UUID gateId);

    List<GateReviewSlotEntity> findByCycleId(UUID cycleId);

    /** Caller holds gate then cycle (for verdicts), or gate (for comments), before locking the slot. */
    Optional<GateReviewSlotEntity> findByIdForUpdate(UUID id);

    GateReviewSlotEntity save(GateReviewSlotEntity entity);
}
