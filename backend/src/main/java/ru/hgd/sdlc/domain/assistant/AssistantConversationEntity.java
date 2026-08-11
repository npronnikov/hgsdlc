package ru.hgd.sdlc.domain.assistant;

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
@Entity
@Table(name = "assistant_conversations")
public class AssistantConversationEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    /**
     * When non-null, this conversation is the chat thread for a specific gate
     * (1:1). Gate-driven Q&A persists here as assistant messages; access is
     * gated by gate-RBAC ({@code requireGateRespond}), not the owner check.
     * Plain scalar UUID — house style per {@code AuditEventEntity.gateId} (no
     * FK, so the conversation outlives the gate).
     */
    @Column(name = "gate_id")
    private UUID gateId;

    @Column(length = 120)
    private String title;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
