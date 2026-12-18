package ru.hgd.sdlc.application.execution.port.in;

import java.util.Optional;
import java.util.UUID;

/** Read the assigned worker for owner-routed operations. */
public interface RunOwnerQueries {
    Optional<String> findOwner(UUID runId);
}
