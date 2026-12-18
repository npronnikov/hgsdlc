package ru.hgd.sdlc.application.auth.command;

public record LoginCommand(
        String username,
        String password
) {
}
