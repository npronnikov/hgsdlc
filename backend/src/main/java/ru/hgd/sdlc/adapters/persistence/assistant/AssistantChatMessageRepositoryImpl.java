package ru.hgd.sdlc.adapters.persistence.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
@RequiredArgsConstructor
public class AssistantChatMessageRepositoryImpl implements AssistantChatMessageRepository {
    private final AssistantChatMessageJpaRepository repository;

    @Override
    public AssistantChatMessageEntity save(AssistantChatMessageEntity message) {
        return repository.save(message);
    }

    // Own physical tx (#4): on a unique-index violation the ConflictException must propagate in
    // normal control-flow WITHOUT marking the caller's tx rollback-only — otherwise a legit
    // idempotent-key replay throws UnexpectedRollbackException at the outer commit (HTTP 500).
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AssistantChatMessageEntity saveAndFlush(AssistantChatMessageEntity message) {
        try {
            return repository.saveAndFlush(message);
        } catch (DataIntegrityViolationException ex) {
            // Port boundary: translate the unique-constraint violation into a ConflictException.
            ConflictException conflict = new ConflictException("Idempotency key already reserved");
            conflict.initCause(ex);
            throw conflict;
        }
    }

    @Override
    public List<AssistantChatMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId) {
        return repository.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    @Override
    public List<AssistantChatMessageEntity> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId) {
        return repository.findTop20ByConversationIdOrderByCreatedAtDesc(conversationId);
    }

    @Override
    public void deleteByConversationId(UUID conversationId) {
        repository.deleteByConversationId(conversationId);
    }

    @Override
    public Optional<String> findAgentReplyByConversationIdAndIdempotencyKey(UUID conversationId, String idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return repository.findAgentReplyByConversationIdAndIdempotencyKey(conversationId, idempotencyKey)
                .stream()
                .findFirst();
    }

    @Override
    public Optional<Instant> findKeyedUserCreatedAt(UUID conversationId, String idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return repository.findKeyedUserCreatedAt(conversationId, idempotencyKey);
    }

    @Override
    public Optional<String> findKeyedUserTurnId(UUID conversationId, String idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return repository.findKeyedUserTurnId(conversationId, idempotencyKey);
    }

    @Override
    public boolean hasErrorAgentReplyByIdempotencyKey(UUID conversationId, String idempotencyKey) {
        if (idempotencyKey == null) {
            return false;
        }
        return repository.hasErrorAgentReplyByIdempotencyKey(conversationId, idempotencyKey);
    }

    @Override
    public List<AssistantChatMessageEntity> findFirstPageByConversationId(UUID conversationId, int limit) {
        return repository.findFirstPageByConversationId(conversationId, PageRequest.ofSize(bounded(limit)));
    }

    @Override
    public List<AssistantChatMessageEntity> findPageByConversationIdAfter(
            UUID conversationId, Instant afterCreatedAt, UUID afterId, int limit) {
        return repository.findPageByConversationIdAfter(
                conversationId, afterCreatedAt, afterId, PageRequest.ofSize(bounded(limit)));
    }

    private static int bounded(int limit) {
        return Math.max(1, Math.min(limit, 500));
    }
}
