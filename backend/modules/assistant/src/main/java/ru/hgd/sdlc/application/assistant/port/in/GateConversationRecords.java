package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Assistant-owned conversation persistence used by the Gate owner after its existing admission and locks. */
public interface GateConversationRecords {
    boolean active(UUID conversationId);
    UUID create(UUID ownerUserId, String title, Instant now);
    void bind(UUID conversationId, String workerId, UUID runId);
    void append(UUID conversationId, String role, String content);
    List<AssistantChatMessageEntity> messages(UUID conversationId);
    void delete(Collection<UUID> conversations);
}
