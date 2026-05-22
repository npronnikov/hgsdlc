package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantProposalRepository {
    AssistantProposalEntity save(AssistantProposalEntity proposal);

    Optional<AssistantProposalEntity> findById(UUID id);

    // Owner-scoped listing; a foreign conversation simply reads as empty.
    List<AssistantProposalEntity> findByOwnerUserIdAndConversationId(UUID ownerUserId, UUID conversationId);

    // Owner-wide PENDING listing (client rehydration after reload / SSE reconnect gap).
    List<AssistantProposalEntity> findPendingByOwnerUserId(UUID ownerUserId);
}
