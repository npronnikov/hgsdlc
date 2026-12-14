package ru.hgd.sdlc.application.auth.command;

import java.util.UUID;

public record DeleteUserCommand(
        UUID targetId,
        String callerUsername
) {
}
