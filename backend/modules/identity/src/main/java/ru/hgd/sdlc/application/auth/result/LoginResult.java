package ru.hgd.sdlc.application.auth.result;

import ru.hgd.sdlc.domain.auth.AuthSession;

public record LoginResult(
        AuthSession session,
        String token
) {
}
