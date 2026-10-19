package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

import java.util.List;
import java.util.UUID;

@Transactional
public class GateReviewCommentRepositoryImpl implements GateReviewCommentRepository {
    private final GateReviewCommentJpaRepository repository;

    private final GateReviewReplyJpaRepository replies;

    public GateReviewCommentRepositoryImpl(GateReviewCommentJpaRepository repository, GateReviewReplyJpaRepository replies) {
        this.replies = replies;
        this.repository = repository;
    }

    @Override
    public List<GateReviewCommentEntity> findByGateIdOrderByCreatedAtAscIdAsc(UUID gateId) {
        var roots = repository.findByGateIdOrderByCreatedAtAscIdAsc(gateId);
        var grouped = replies.findByGateIdOrderByCreatedAtAscIdAsc(gateId).stream()
                .collect(java.util.stream.Collectors.groupingBy(ru.hgd.sdlc.domain.execution.GateReviewReplyEntity::getRootCommentId));
        roots.forEach(root -> root.setReplies(grouped.getOrDefault(root.getId(), List.of())));
        return roots;
    }

    @Override
    public java.util.Optional<GateReviewCommentEntity> findById(UUID id) { return repository.findById(id); }

    @Override
    public ru.hgd.sdlc.domain.execution.GateReviewReplyEntity saveReply(ru.hgd.sdlc.domain.execution.GateReviewReplyEntity entity) {
        return replies.save(entity);
    }

    @Override
    public GateReviewCommentEntity save(GateReviewCommentEntity entity) {
        return repository.save(entity);
    }
}
