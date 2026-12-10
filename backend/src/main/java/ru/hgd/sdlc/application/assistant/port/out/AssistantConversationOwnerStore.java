package ru.hgd.sdlc.application.assistant.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Placement columns installed by the worker schema migration. */
public interface AssistantConversationOwnerStore {
    record Binding(String workerId, UUID runId) {}

    Optional<Binding> find(UUID conversationId, UUID userId);

    Optional<Binding> lock(UUID conversationId, UUID userId);

    Optional<Binding> findDeleted(UUID conversationId, UUID userId);

    void bind(UUID conversationId, UUID userId, Binding owner);

    Instant now();
}
