package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.User;

public interface AuthQueryUseCase {
    User authenticate(String token);
}
