package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

import java.util.List;
import java.util.UUID;

public interface GateReviewCommentJpaRepository extends JpaRepository<GateReviewCommentEntity, UUID> {
    List<GateReviewCommentEntity> findByGateIdOrderByCreatedAtAscIdAsc(UUID gateId);
}
