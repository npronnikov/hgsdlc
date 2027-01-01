package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.port.in.AssistantDatabaseClock;
import java.util.Optional;
import java.util.UUID;

/** Placement columns installed by the worker schema migration. */
public interface AssistantConversationOwnerStore extends AssistantDatabaseClock {
    record Binding(String workerId, UUID runId) {}

    /** Serialize first creation and draft binding across API instances. */
    void lockUser(UUID userId);

    Optional<Binding> find(UUID conversationId, UUID userId);

    Optional<Binding> lock(UUID conversationId, UUID userId);

    void bind(UUID conversationId, UUID userId, Binding owner);
}
