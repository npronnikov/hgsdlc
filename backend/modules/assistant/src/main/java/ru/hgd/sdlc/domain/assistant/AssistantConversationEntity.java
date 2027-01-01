package ru.hgd.sdlc.domain.assistant;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssistantConversationEntity {

    private UUID id;

    private UUID ownerUserId;

    private String title;

    // The active page key is unique per owner, including gate:{id}.
    private String contextKey;

    private ConversationKind conversationKind;

    // Legacy value. Retention is independent of the login session.
    private UUID authSessionId;

    private Instant newSessionAt;

    private Instant createdAt;

    private Instant updatedAt;

    // LC-1: set on delete; the row and its messages stay for audit while all active reads filter it out.
    private Instant deletedAt;
}
