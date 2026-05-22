package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.AuthBootstrapState;

import java.util.Optional;

public interface AuthBootstrapStateRepository {
    Optional<AuthBootstrapState> lockSingleton();

    AuthBootstrapState save(AuthBootstrapState state);
}
