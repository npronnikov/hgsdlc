package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.event.RunChangedEvent;

/** Publishes a Run change within the same transaction that writes it. */
@FunctionalInterface
public interface RunEventPublisher {
    void publish(RunChangedEvent event);
}
