package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.User;

/** Authenticate a presented session with the restricted Worker database credential. */
public interface WorkerSessionQuery {
    User authenticate(String token);
}
