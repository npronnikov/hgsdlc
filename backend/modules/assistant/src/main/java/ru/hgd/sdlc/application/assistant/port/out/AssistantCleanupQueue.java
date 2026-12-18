package ru.hgd.sdlc.application.assistant.port.out;

import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;

/** Execution-owned workspace cleanup queue, joined to Assistant deletion transactions. */
public interface AssistantCleanupQueue {
    boolean lockOwners(Collection<String> workerIds);
    void enqueueConversation(String workerId, UUID conversationId, Path path);
}
