package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Assistant-owned conversation persistence used by the Gate owner after its existing admission and locks. */
public interface GateConversationRecords {
    UUID create(UUID ownerUserId, UUID gateId, String title, Instant now);
    void bind(UUID conversationId, String workerId, UUID runId);
    Optional<String> acceptQuestion(UUID id, UUID userId, String question, String key);
    void recordAnswer(UUID id, String answer, String key, boolean error);
    void deleteByRunIds(Collection<UUID> runs);
    List<AssistantChatMessageEntity> messages(UUID conversationId);
    void delete(Collection<UUID> conversations);
}
