package ru.hgd.sdlc.application.assistant.port.out;

import java.util.UUID;

/** The Gate owner removes orphaned links when the referenced Assistant conversation is deleted. */
public interface AssistantGateLinks {
    void deleteByConversationId(UUID conversationId);
}
