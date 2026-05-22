package ru.hgd.sdlc.application.auth.command;

import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;

import java.util.Set;
import java.util.UUID;

public record CreateUserCommand(
        String username,
        String displayName,
        String password,
        Set<Role> roles,
        GlobalRole globalRole,
        TeamRole teamRole,
        UUID teamId
) {
}
