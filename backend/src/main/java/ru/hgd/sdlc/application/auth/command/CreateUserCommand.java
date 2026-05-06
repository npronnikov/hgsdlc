package ru.hgd.sdlc.application.auth.command;

import ru.hgd.sdlc.domain.auth.Role;

import java.util.Set;

public record CreateUserCommand(
        String username,
        String displayName,
        String password,
        Set<Role> roles
) {
}
