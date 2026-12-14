package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;
import java.util.List;
import java.util.UUID;

public interface GateReviewReplyJpaRepository extends JpaRepository<GateReviewReplyEntity, UUID> {
    List<GateReviewReplyEntity> findByGateIdOrderByCreatedAtAscIdAsc(UUID gateId);
}
