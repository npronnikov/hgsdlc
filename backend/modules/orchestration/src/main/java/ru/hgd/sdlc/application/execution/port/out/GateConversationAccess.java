package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Conversation operations coordinated with the execution owner's Gate admission transaction. */
public interface GateConversationAccess {
    Optional<UUID> findCurrent(UUID gateId, UUID userId);

    UUID create(UUID ownerUserId, UUID gateId, String title, Instant now);

    void bind(UUID conversationId, String workerId, UUID runId);

    Optional<String> acceptQuestion(UUID id, UUID userId, String question, String key);
    void recordAnswer(UUID id, String answer, String key, boolean error);
    void deleteByRunIds(Collection<UUID> runs);

    List<GateChatMessageView> messages(UUID conversationId);

    void delete(Collection<UUID> conversations);

    Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId, UUID userId);

    Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds, UUID userId);
}
