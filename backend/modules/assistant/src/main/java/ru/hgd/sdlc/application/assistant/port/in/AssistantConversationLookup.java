package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import java.util.Optional;
import java.util.UUID;

/** Trusted local owner cleanup may check for an active conversation (deleted rows are absent). */
public interface AssistantConversationLookup {
    Optional<AssistantConversationEntity> findById(UUID id);
}
