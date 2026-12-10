package ru.hgd.sdlc.domain.assistant;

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
@Entity
@DynamicUpdate
@Table(name = "assistant_conversations")
public class AssistantConversationEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(length = 120)
    private String title;

    // ASSISTANT chats carry the page context they were opened on (run:{id}, gate:{id}, screen:X, ...); GATE rows keep null.
    @Column(name = "context_key", length = 120)
    private String contextKey;

    // ASSISTANT counts toward the per-user conversation cap; GATE does not and is read-only from the assistant surface.
    @Enumerated(EnumType.STRING)
    @Column(name = "conversation_kind", nullable = false)
    private ConversationKind conversationKind;

    // LC-2: no FK — sessions die on logout/expiry, the sweeper resolves liveness by id instead.
    @Column(name = "auth_session_id", updatable = false)
    private UUID authSessionId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // LC-1: set on delete; the row and its messages stay for audit while all active reads filter it out.
    @Column(name = "deleted_at")
    private Instant deletedAt;
}
