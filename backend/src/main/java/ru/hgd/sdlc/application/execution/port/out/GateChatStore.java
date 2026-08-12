package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.GateChatMessageView;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

// Execution-owned port; implemented by the assistant persistence adapter (inverts execution -> assistant coupling).
public interface GateChatStore {

    // Owner is the run creator; gate-RBAC governs access, ownership is nominal.
    UUID resolveOrCreateConversation(UUID gateId, UUID ownerUserId);

    void writeMessage(UUID conversationId, String role, String content);

    // Oldest-first.
    List<GateChatMessageView> findMessagesByGateId(UUID gateId);

    // No-op for an empty / unknown gate set.
    void deleteByGateIds(Collection<UUID> gateIds);
}
