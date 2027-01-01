package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.in.GateChatHistory;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// Execution-owned port; implemented by the assistant persistence adapter (inverts execution -> assistant coupling).
public interface GateChatStore extends GateChatHistory {

    /** Bind under the current worker, Run and Gate locks after rechecking the caller's access. */
    UUID resolveOwnedConversation(Identity owner, RunEntity run, GateInstanceEntity gate, UUID ownerUserId,
            Runnable requireAccess);

    Optional<UUID> findBoundConversationId(UUID gateId, UUID runId, String workerId, UUID userId);

    Optional<String> acceptQuestion(UUID id, UUID userId, String question, String key);
    void recordAnswer(UUID id, String answer, String key, boolean error);
    void deleteByRunIds(Collection<UUID> runs);

    // No-op for an empty / unknown gate set.
    void deleteByGateIds(Collection<UUID> gateIds);

    // Bulk gateId -> active chat backlink for a gate list; soft-deleted conversations read as absent.
    Map<UUID, GateChatInfoView> findChatInfoByGateIds(Collection<UUID> gateIds, UUID userId);
}
