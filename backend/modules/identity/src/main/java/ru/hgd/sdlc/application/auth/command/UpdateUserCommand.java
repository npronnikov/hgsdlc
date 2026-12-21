package ru.hgd.sdlc.application.auth.command;

import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;

import java.util.Set;
import java.util.UUID;

public record UpdateUserCommand(
        UUID targetId,
        String callerUsername,
        String displayName,
        Set<Role> roles,
        GlobalRole globalRole,
        TeamRole teamRole,
        UUID teamId,
        Boolean enabled,
        /** Причина блокировки или разблокировки: остаётся только в журнале действий. */
        String reason
) {
}
