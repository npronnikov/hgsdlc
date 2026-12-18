package ru.hgd.sdlc.adapters.persistence.assistant;

import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "AssistantChatMessageEntity")
@Table(name = "assistant_chat_messages")
public class AssistantChatMessagePersistenceEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(nullable = false, length = 8)
    private String role;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    // USER-turn key; replay hits the unique index and returns the cached agent reply.
    @Column(name = "idempotency_key", length = 120)
    private String idempotencyKey;

    // AGENT error rows are excluded from idempotency replay so a retry re-runs the agent.
    @Column(name = "error_flag")
    private Boolean errorFlag;

    // Binds a USER message and its AGENT reply to the same turn; replay matches on it instead of createdAt>= so a later successful turn never masquerades as a failed turn's reply.
    @Column(name = "turn_id", length = 36)
    private String turnId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    static AssistantChatMessagePersistenceEntity fromDomain(AssistantChatMessageEntity value) {
        return AssistantChatMessagePersistenceEntity.builder()
                .id(value.getId()).conversationId(value.getConversationId()).role(value.getRole()).content(value.getContent())
                .idempotencyKey(value.getIdempotencyKey()).errorFlag(value.getErrorFlag()).turnId(value.getTurnId()).createdAt(value.getCreatedAt()).build();
    }

    public AssistantChatMessageEntity toDomain() {
        return AssistantChatMessageEntity.builder()
                .id(id).conversationId(conversationId).role(role).content(content)
                .idempotencyKey(idempotencyKey).errorFlag(errorFlag).turnId(turnId).createdAt(createdAt).build();
    }
}
