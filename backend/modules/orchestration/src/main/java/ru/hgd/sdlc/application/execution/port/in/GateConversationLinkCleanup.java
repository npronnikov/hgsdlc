package ru.hgd.sdlc.application.execution.port.in;

import java.util.UUID;

/** Remove links owned by Gates after the linked conversation is deleted. */
public interface GateConversationLinkCleanup {
    void deleteByConversationId(UUID conversationId);
}
