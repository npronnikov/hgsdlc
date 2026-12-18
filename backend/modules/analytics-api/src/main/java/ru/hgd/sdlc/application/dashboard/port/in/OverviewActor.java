package ru.hgd.sdlc.application.dashboard.port.in;

import java.util.Set;
import java.util.UUID;

/** Verified caller identity and authorization claims; never includes session credentials or password data. */
public record OverviewActor(UUID id, String username, UUID teamId, String globalRole, String teamRole,
                            Set<String> effectiveRoles, boolean enabled) {
    public OverviewActor {
        effectiveRoles = effectiveRoles == null ? Set.of() : Set.copyOf(effectiveRoles);
    }
}
