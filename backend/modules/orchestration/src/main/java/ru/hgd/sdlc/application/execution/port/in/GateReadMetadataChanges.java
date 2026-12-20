package ru.hgd.sdlc.application.execution.port.in;

import java.util.Set;
import java.util.UUID;

/** Record external metadata invalidations for open gates in the caller's write transaction. */
public interface GateReadMetadataChanges {
    void participantChanged(UUID userId);
    void projectTeamsChanged(Set<UUID> projectIds);
}
