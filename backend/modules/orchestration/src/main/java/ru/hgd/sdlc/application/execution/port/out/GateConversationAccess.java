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
    boolean active(UUID conversationId);

    UUID create(UUID ownerUserId, String title, Instant now);

    void bind(UUID conversationId, String workerId, UUID runId);

    void append(UUID conversationId, String role, String content);

    List<GateChatMessageView> messages(UUID conversationId);

    void delete(Collection<UUID> conversations);

    Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId);

    Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds);
}
