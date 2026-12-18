package ru.hgd.sdlc.domain.assistant;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssistantChatMessageEntity {

    private UUID id;

    private UUID conversationId;

    private String role;

    private String content;

    // USER-turn key; replay hits the unique index and returns the cached agent reply.
    private String idempotencyKey;

    // AGENT error rows are excluded from idempotency replay so a retry re-runs the agent.
    private Boolean errorFlag;

    // Binds a USER message and its AGENT reply to the same turn; replay matches on it instead of createdAt>= so a later successful turn never masquerades as a failed turn's reply.
    private String turnId;

    private Instant createdAt;
}
