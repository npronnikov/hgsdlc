package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantConversationRepository {
    AssistantConversationEntity save(AssistantConversationEntity conversation);

    Optional<AssistantConversationEntity> findById(UUID id);

    List<AssistantConversationEntity> findByOwnerUserIdOrderByUpdatedAtDesc(UUID ownerUserId);

    void deleteById(UUID id);
}
