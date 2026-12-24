package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

import java.util.List;
import java.util.UUID;

public interface GateReviewCommentJpaRepository extends JpaRepository<GateReviewCommentEntity, UUID> {
    List<GateReviewCommentEntity> findByGateIdOrderByCreatedAtAscIdAsc(UUID gateId);
    @org.springframework.data.jpa.repository.Query("select c.id from GateReviewCommentEntity c where c.gateId = :gateId and c.deletedAt is not null")
    List<UUID> deletedIds(UUID gateId);
}
