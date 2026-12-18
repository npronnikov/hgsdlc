package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;

import java.util.List;
import java.util.UUID;

public interface AssistantProposals {
    List<AssistantProposalEntity> list(UUID ownerUserId, UUID conversationId);
    List<AssistantProposalEntity> listPending(UUID ownerUserId);
    AssistantProposalEntity decide(UUID proposalId, UUID callerUserId, boolean accept);
}
