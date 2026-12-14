package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
public class DefaultIdentityAdapter implements IdentityPort {
    @Override
    public String resolveActorId(User user) {
        return user == null ? "system" : user.getUsername();
    }
}
