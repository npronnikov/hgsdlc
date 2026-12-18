package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.AuthSession;

import java.util.Optional;

/** Resolve a presented session for conversation lifetime binding. */
public interface SessionIdentityQueries {
    Optional<AuthSession> findByToken(String token);
}
