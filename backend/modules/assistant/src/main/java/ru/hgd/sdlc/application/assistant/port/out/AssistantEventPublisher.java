package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.AssistantChangedEvent;

/** Local delivery can use the existing redacted wire data; split transport carries only identifiers. */
@FunctionalInterface
public interface AssistantEventPublisher {
    void publish(AssistantChangedEvent change, String localWireData);
}
