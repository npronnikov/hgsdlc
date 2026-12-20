package ru.hgd.sdlc.application.webhook.event;

import java.util.Set;
import java.util.UUID;

/** Published by the transaction which changes the records returned for these runs. */
public record OutboundRecordsChanged(Set<UUID> runIds) {
    public OutboundRecordsChanged {
        runIds = Set.copyOf(runIds);
    }
}
