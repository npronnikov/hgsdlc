package ru.hgd.sdlc.application.auth.event;

import java.util.Set;
import java.util.UUID;

/** A persisted profile label or team candidate changed in the publishing transaction. */
public record UserIdentityChanged(UUID userId, boolean attributionChanged, Set<UUID> affectedTeamIds) {
    public UserIdentityChanged {
        affectedTeamIds = Set.copyOf(affectedTeamIds);
    }
}
