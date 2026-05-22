package ru.hgd.sdlc.domain.execution;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

// Lives in domain.execution to break the application.assistant <-> application.execution compile-time cycle.
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "gate_conversation_link")
public class GateConversationLink {

    @Id
    @Column(name = "gate_id", nullable = false, updatable = false)
    private UUID gateId;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
