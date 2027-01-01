package ru.hgd.sdlc.application.assistant.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.UUID;

/** DB2 soft-delete and enqueue in the caller's transaction. */
public interface AssistantConversationCleanup {
    void delete(Collection<UUID> conversations, Instant now);

    int expire(Instant now, Instant retentionCutoff);
}
