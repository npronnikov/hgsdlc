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

    // ASSISTANT chats carry the page context they were opened on (run:{id}, gate:{id}, screen:X, ...); GATE rows keep null.
    private String contextKey;

    // ASSISTANT counts toward the per-user conversation cap; GATE does not and is read-only from the assistant surface.
    private ConversationKind conversationKind;

    // LC-2: no FK — sessions die on logout/expiry, the sweeper resolves liveness by id instead.
    private UUID authSessionId;

    private Instant createdAt;

    private Instant updatedAt;

    // LC-1: set on delete; the row and its messages stay for audit while all active reads filter it out.
    private Instant deletedAt;
}
