package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.User;

import java.util.Set;
import java.util.UUID;

/** Authenticate a presented session with the restricted Worker database credential. */
public interface WorkerSessionQuery {
    User authenticate(String token);

    /** Recheck a verified API-to-owner request. Does not create or touch a user session. */
    KeyUser authenticateOwnerRead(UUID keyId, UUID actorUserId);

    record KeyUser(User user, Set<String> projectIds) {}
}
