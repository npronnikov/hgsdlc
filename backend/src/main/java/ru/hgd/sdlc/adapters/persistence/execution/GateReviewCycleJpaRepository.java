package ru.hgd.sdlc.adapters.persistence.execution;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.GateReviewCycleEntity;

import java.util.Optional;
import java.util.UUID;

public interface GateReviewCycleJpaRepository extends JpaRepository<GateReviewCycleEntity, UUID> {
    @Query("""
            select c from GateReviewCycleEntity c, GateInstanceEntity g
            where c.gateId = g.id
              and c.status = ru.hgd.sdlc.domain.execution.GateReviewCycleStatus.COMPLETED_UNANIMOUS
              and g.status = ru.hgd.sdlc.domain.execution.GateStatus.REVIEW_IN_PROGRESS
              and g.closedAt is null
            """)
    java.util.List<GateReviewCycleEntity> findUnanimousOutcomes();

    Optional<GateReviewCycleEntity> findByGateId(UUID gateId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from GateReviewCycleEntity c where c.id = :id")
    Optional<GateReviewCycleEntity> findByIdForUpdate(@Param("id") UUID id);
}
