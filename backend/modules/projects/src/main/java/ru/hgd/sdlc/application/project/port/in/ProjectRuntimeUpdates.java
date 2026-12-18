package ru.hgd.sdlc.application.project.port.in;

import java.time.Instant;
import java.util.Collection;
import java.util.UUID;

public interface ProjectRuntimeUpdates {
    /** Clear deleted Run references while the caller owns the coordinated project locks. */
    void clearLastRunReferences(Collection<UUID> runIds, Instant now);
}
