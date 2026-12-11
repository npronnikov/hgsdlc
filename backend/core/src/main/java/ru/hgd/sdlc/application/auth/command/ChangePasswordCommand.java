package ru.hgd.sdlc.application.auth.command;

import java.util.UUID;

public record ChangePasswordCommand(
        UUID targetId,
        String newPassword
) {
}
