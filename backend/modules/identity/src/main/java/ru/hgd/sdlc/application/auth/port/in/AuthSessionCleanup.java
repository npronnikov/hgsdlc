package ru.hgd.sdlc.application.auth.port.in;

import java.time.Instant;

/** Command-role cleanup of expired local sessions, one batch per invocation. */
public interface AuthSessionCleanup {
    int deleteExpired(Instant cutoff, int limit);
}
