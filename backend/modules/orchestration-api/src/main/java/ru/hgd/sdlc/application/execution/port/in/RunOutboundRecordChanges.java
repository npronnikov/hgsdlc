package ru.hgd.sdlc.application.execution.port.in;

import java.util.Set;
import java.util.UUID;

/** Registers outbound record changes in the calling transaction. */
public interface RunOutboundRecordChanges {
    void record(Set<UUID> runIds);
}
