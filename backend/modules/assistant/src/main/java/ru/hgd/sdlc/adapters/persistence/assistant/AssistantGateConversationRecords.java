package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.in.GateConversationRecords;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class AssistantGateConversationRecords implements GateConversationRecords {
    private final AssistantConversationRepository conversations;
    private final AssistantChatMessageRepository messages;
    private final JdbcTemplate jdbc;

    public AssistantGateConversationRecords(AssistantConversationRepository conversations,
                                            AssistantChatMessageRepository messages, JdbcTemplate jdbc) {
        this.conversations = conversations;
        this.messages = messages;
        this.jdbc = jdbc;
    }

    @Override public UUID create(UUID ownerUserId, UUID gateId, String title, Instant now) {
        return conversations.save(AssistantConversationEntity.builder().id(UUID.randomUUID())
                .ownerUserId(ownerUserId).contextKey("gate:" + gateId).title(title).conversationKind(ConversationKind.GATE)
                .createdAt(now).updatedAt(now).build()).getId();
    }

    @Override public void bind(UUID conversationId, String workerId, UUID runId) {
        if (jdbc.update("""
                UPDATE assistant_conversations SET worker_id=?, bound_run_id=?
                WHERE id=? AND deleted_at IS NULL AND conversation_kind='GATE'
                    AND ((worker_id IS NULL AND bound_run_id IS NULL) OR (worker_id=? AND bound_run_id=?))
                """, workerId, runId, conversationId, workerId, runId) != 1) {
            throw new ConflictException("The Gate conversation binding changed");
        }
    }

    @Override public Optional<String> acceptQuestion(UUID id, UUID userId, String question, String key) {
        if (jdbc.queryForList("""
                SELECT id FROM assistant_conversations WHERE id=? AND owner_user_id=? AND deleted_at IS NULL
                  AND conversation_kind='GATE' AND worker_id IS NOT NULL FOR UPDATE
                """, UUID.class, id, userId).isEmpty()) throw new ConflictException("Gate chat changed");
        if (key != null && messages.findKeyedUserTurnId(id, key).isPresent()) {
            return Optional.of(messages.findAgentReplyByConversationIdAndIdempotencyKey(id, key)
                    .orElseThrow(() -> new ConflictException("Gate turn already submitted")));
        }
        append(id, "user", question, key, UUID.randomUUID().toString(), false);
        return Optional.empty();
    }

    @Override public void recordAnswer(UUID id, String answer, String key, boolean error) {
        String turnId = key == null ? null : messages.findKeyedUserTurnId(id, key).orElseThrow();
        append(id, "agent", answer, null, turnId, error);
    }

    private void append(UUID id, String role, String content, String key, String turnId, boolean error) {
        Instant now = Instant.now();
        if (jdbc.update("""
                UPDATE assistant_conversations SET updated_at=?
                WHERE id=? AND conversation_kind='GATE' AND deleted_at IS NULL
                """, java.sql.Timestamp.from(now), id) != 1) throw new ConflictException("Gate chat changed");
        messages.save(AssistantChatMessageEntity.builder().id(UUID.randomUUID())
                .conversationId(id).role(role).content(SecretRedactor.redact(content)).createdAt(now)
                .turnId(turnId).idempotencyKey(key).errorFlag(error).build());
    }

    @Override public void deleteByRunIds(Collection<UUID> runs) {
        for (UUID runId : runs) {
            var ids = jdbc.queryForList("""
                    SELECT id FROM assistant_conversations WHERE conversation_kind='ASSISTANT' AND deleted_at IS NULL
                    AND (bound_run_id=? OR context_key=?)
                    """, UUID.class, runId, "run:" + runId);
            if (!ids.isEmpty()) conversations.deleteByIds(ids);
        }
    }

    @Override @Transactional(readOnly = true)
    public List<AssistantChatMessageEntity> messages(UUID conversationId) {
        return messages.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    @Override public void delete(Collection<UUID> conversations) {
        this.conversations.deleteByIds(conversations);
    }
}
