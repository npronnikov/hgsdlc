package ru.hgd.sdlc.application.auth.command;

import ru.hgd.sdlc.domain.auth.Role;

import java.util.Set;
import java.util.UUID;

public record UpdateUserCommand(
        UUID targetId,
        String callerUsername,
        String displayName,
        Set<Role> roles,
        Boolean enabled
) {
}
