package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface AuthQueryUseCase {
    User authenticate(String token);

    /** Результат проверки токена: пользователь и идентификатор его сессии. */
    record AuthenticatedSession(User user, UUID sessionId) {
    }

    /** То же, что {@link #authenticate}, но с идентификатором сессии — для журнала действий. */
    default AuthenticatedSession authenticateSession(String token) {
        User user = authenticate(token);
        return user == null ? null : new AuthenticatedSession(user, null);
    }
}
