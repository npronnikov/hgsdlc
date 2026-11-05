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

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AssistantChatMessageEntity saveAndFlush(AssistantChatMessageEntity message) {
        try {
            return repository.saveAndFlush(message);
        } catch (DataIntegrityViolationException ex) {
            // P02: только известное ограничение ux_assistant_chat_messages_idem
            // переводится в конфликт; неизвестные integrity-сбои пробрасываются.
            Throwable root = ex.getMostSpecificCause();
            String detail = root.getMessage() == null
                    ? ""
                    : root.getMessage().toLowerCase(java.util.Locale.ROOT);
            if (detail.contains("ux_assistant_chat_messages_idem")) {
                ConflictException conflict = new ConflictException("Idempotency key already reserved");
                conflict.initCause(ex);
                throw conflict;
            }
            throw ex;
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
    public List<AssistantChatMessageEntity> findPageByConversationIdBefore(
            UUID conversationId, Instant beforeCreatedAt, UUID beforeId, int limit) {
        return repository.findPageByConversationIdBefore(
                conversationId, beforeCreatedAt, beforeId, PageRequest.ofSize(bounded(limit)));
    }

    private static int bounded(int limit) {
        return Math.max(1, Math.min(limit, 500));
    }
}
