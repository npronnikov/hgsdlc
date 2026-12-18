package ru.hgd.sdlc.application.execution.port.in;

import java.util.Optional;
import java.util.UUID;

/** Verify the Run association of a Gate before owner-local I/O. */
public interface GateRunLookup {
    Optional<UUID> findRunIdByGateId(UUID gateId);
}
