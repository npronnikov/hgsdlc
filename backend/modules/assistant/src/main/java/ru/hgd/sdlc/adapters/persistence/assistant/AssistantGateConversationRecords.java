package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.in.GateConversationRecords;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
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

    @Override public boolean active(UUID conversationId) {
        return conversations.findById(conversationId).isPresent();
    }

    @Override public UUID create(UUID ownerUserId, String title, Instant now) {
        return conversations.save(AssistantConversationEntity.builder().id(UUID.randomUUID())
                .ownerUserId(ownerUserId).title(title).conversationKind(ConversationKind.GATE)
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

    @Override public void append(UUID conversationId, String role, String content) {
        messages.save(AssistantChatMessageEntity.builder().id(UUID.randomUUID())
                .conversationId(conversationId).role(role).content(content).createdAt(Instant.now()).build());
        conversations.findById(conversationId).ifPresent(conversation -> {
            conversation.setUpdatedAt(Instant.now());
            conversations.save(conversation);
        });
    }

    @Override @Transactional(readOnly = true)
    public List<AssistantChatMessageEntity> messages(UUID conversationId) {
        return messages.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    @Override public void delete(Collection<UUID> conversations) {
        this.conversations.deleteByIds(conversations);
    }
}
