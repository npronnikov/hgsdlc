package ru.hgd.sdlc.adapters.persistence.assistant;

import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "AssistantConversationEntity")
@DynamicUpdate
@Table(name = "assistant_conversations")
public class AssistantConversationPersistenceEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(length = 120)
    private String title;

    // Personal page key, including gate:{id} for Gate conversations.
    @Column(name = "context_key", length = 120)
    private String contextKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "conversation_kind", nullable = false)
    private ConversationKind conversationKind;

    // Legacy column. Login sessions no longer own personal conversations.
    @Column(name = "auth_session_id", updatable = false)
    private UUID authSessionId;

    @Column(name = "new_session_at", updatable = false)
    private Instant newSessionAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // LC-1: set on delete; the row and its messages stay for audit while all active reads filter it out.
    @Column(name = "deleted_at")
    private Instant deletedAt;

    static AssistantConversationPersistenceEntity fromDomain(AssistantConversationEntity value) {
        return AssistantConversationPersistenceEntity.builder()
                .id(value.getId()).ownerUserId(value.getOwnerUserId()).title(value.getTitle()).contextKey(value.getContextKey())
                .conversationKind(value.getConversationKind()).authSessionId(value.getAuthSessionId()).createdAt(value.getCreatedAt()).updatedAt(value.getUpdatedAt())
                .newSessionAt(value.getNewSessionAt()).deletedAt(value.getDeletedAt()).build();
    }

    public AssistantConversationEntity toDomain() {
        return AssistantConversationEntity.builder()
                .id(id).ownerUserId(ownerUserId).title(title).contextKey(contextKey)
                .conversationKind(conversationKind).authSessionId(authSessionId).createdAt(createdAt).updatedAt(updatedAt)
                .newSessionAt(newSessionAt).deletedAt(deletedAt).build();
    }
}
