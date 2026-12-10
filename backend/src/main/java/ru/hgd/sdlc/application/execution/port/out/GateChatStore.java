package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// Execution-owned port; implemented by the assistant persistence adapter (inverts execution -> assistant coupling).
public interface GateChatStore {

    // Owner is the run creator; gate-RBAC governs access, ownership is nominal.
    // The conversation title is fixed at creation from the flow snapshot node title (fallback nodeId).
    UUID resolveOrCreateConversation(UUID gateId, UUID ownerUserId, String flowSnapshotJson, String nodeId);

    /** Bind under the current worker, Run and Gate locks after rechecking the caller's access. */
    UUID resolveOwnedConversation(Identity owner, RunEntity run, GateInstanceEntity gate, UUID ownerUserId,
            Runnable requireAccess);

    Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId);

    void writeMessage(UUID conversationId, String role, String content);

    // Oldest-first.
    List<GateChatMessageView> findMessagesByGateId(UUID gateId);

    // No-op for an empty / unknown gate set.
    void deleteByGateIds(Collection<UUID> gateIds);

    // Bulk gateId -> active chat backlink for a gate list; soft-deleted conversations read as absent.
    Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds);
}
