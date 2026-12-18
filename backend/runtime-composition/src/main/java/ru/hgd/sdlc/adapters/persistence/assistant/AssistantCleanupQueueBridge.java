package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.port.out.AssistantCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;

import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;

@Component
public class AssistantCleanupQueueBridge implements AssistantCleanupQueue {
    private final WorkspaceCleanupQueue queue;

    public AssistantCleanupQueueBridge(WorkspaceCleanupQueue queue) {
        this.queue = queue;
    }

    @Override public boolean lockOwners(Collection<String> workerIds) {
        return queue.lockOwners(workerIds);
    }

    @Override public void enqueueConversation(String workerId, UUID conversationId, Path path) {
        queue.enqueue(workerId, WorkspaceCleanupQueue.Kind.ASSISTANT_CONVERSATION, conversationId.toString(), path);
    }
}
