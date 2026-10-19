package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

import java.util.List;
import java.util.UUID;

public interface GateReviewCommentRepository {
    List<GateReviewCommentEntity> findByGateIdOrderByCreatedAtAscIdAsc(UUID gateId);

    java.util.Optional<GateReviewCommentEntity> findById(UUID id);
    ru.hgd.sdlc.domain.execution.GateReviewReplyEntity saveReply(ru.hgd.sdlc.domain.execution.GateReviewReplyEntity entity);

    GateReviewCommentEntity save(GateReviewCommentEntity entity);
}
