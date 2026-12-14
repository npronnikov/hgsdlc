package ru.hgd.sdlc.adapters.persistence.execution;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateReviewSlotJpaRepository extends JpaRepository<GateReviewSlotEntity, UUID> {
    List<GateReviewSlotEntity> findByReviewCycleIdOrderByReviewerRoleAsc(UUID cycleId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from GateReviewSlotEntity s where s.id = :id")
    Optional<GateReviewSlotEntity> findByIdForUpdate(@Param("id") UUID id);

}
