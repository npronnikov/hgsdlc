package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.GateReviewCycleEntity;

import java.util.Optional;
import java.util.UUID;

public interface GateReviewCycleRepository {
    Optional<GateReviewCycleEntity> findById(UUID id);

    java.util.List<GateReviewCycleEntity> findUnanimousOutcomes();

    Optional<GateReviewCycleEntity> findByGateId(UUID gateId);

    /** Caller holds the gate guard; locks remain held until the outer transaction completes. */
    Optional<GateReviewCycleEntity> findByIdForUpdate(UUID id);

    /** Advances the managed version immediately, even when an intermediate verdict leaves status unchanged. */
    void advanceVersion(GateReviewCycleEntity cycle);

    GateReviewCycleEntity save(GateReviewCycleEntity entity);

    void flush();
}
