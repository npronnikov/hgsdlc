package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;
import ru.hgd.sdlc.application.assistant.model.AssistantWireEvent;

import java.util.Optional;

/** Rehydrate a committed owner-scoped proposal change for event transport. */
public interface AssistantProposalEvents {
    Optional<AssistantWireEvent> eventFor(AssistantChangedEvent change);
}
