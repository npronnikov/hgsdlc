package ru.hgd.sdlc.application.dashboard;

import ru.hgd.sdlc.application.dashboard.port.in.OverviewActor;
import ru.hgd.sdlc.domain.auth.User;
import java.util.stream.Collectors;

/** Identity-to-analytics boundary conversion while the runtime's authenticated principal is User. */
public final class OverviewActors {
    private OverviewActors() {}

    public static OverviewActor from(User user) {
        return new OverviewActor(user.getId(), user.getUsername(), user.getTeamId(),
                user.getGlobalRole() == null ? null : user.getGlobalRole().name(),
                user.getTeamRole() == null ? null : user.getTeamRole().name(),
                user.getEffectiveRoles().stream().map(Enum::name).collect(Collectors.toUnmodifiableSet()),
                user.isEnabled());
    }
}
