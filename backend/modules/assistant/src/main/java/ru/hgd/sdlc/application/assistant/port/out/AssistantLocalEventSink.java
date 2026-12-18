package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.AssistantWireEvent;

import java.util.UUID;

/** Local subscriber delivery is supplied only by the Control Plane event transport. */
public interface AssistantLocalEventSink {
    void publish(UUID ownerUserId, AssistantWireEvent event);
}
