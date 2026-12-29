package ru.hgd.sdlc.adapters.persistence.execution;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository.PendingReviewer;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateReviewSlotJpaRepository extends JpaRepository<GateReviewSlotEntity, UUID> {
    List<GateReviewSlotEntity> findByReviewCycleIdOrderByReviewerRoleAsc(UUID cycleId);

    @Query("""
            select new ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository$PendingReviewer(
                s.reviewerRole, s.reviewerUserId
            )
            from GateReviewCycleEntity c join GateReviewSlotEntity s on s.reviewCycleId = c.id
            where c.gateId = :gateId
              and s.status in (ru.hgd.sdlc.domain.execution.GateReviewSlotStatus.PENDING,
                               ru.hgd.sdlc.domain.execution.GateReviewSlotStatus.IN_PROGRESS)
            order by s.reviewerRole
            """)
    List<PendingReviewer> findPendingReviewersByGateId(@Param("gateId") UUID gateId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from GateReviewSlotEntity s where s.id = :id")
    Optional<GateReviewSlotEntity> findByIdForUpdate(@Param("id") UUID id);

}
