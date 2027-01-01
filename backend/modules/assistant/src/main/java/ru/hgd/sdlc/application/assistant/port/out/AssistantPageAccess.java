package ru.hgd.sdlc.application.assistant.port.out;

import java.util.UUID;

/** Rechecks access to the page whose data an assistant session can remember. */
public interface AssistantPageAccess {
    void requireView(UUID userId, String contextKey);
}
