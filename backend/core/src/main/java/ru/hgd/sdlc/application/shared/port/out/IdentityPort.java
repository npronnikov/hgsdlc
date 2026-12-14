package ru.hgd.sdlc.application.shared.port.out;

import ru.hgd.sdlc.domain.auth.User;

public interface IdentityPort {
    String resolveActorId(User user);
}
