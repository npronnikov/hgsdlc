package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.AuthSession;

import java.time.Instant;
import java.util.Optional;

public interface AuthSessionRepository {
    AuthSession save(AuthSession session);

    /** Сессия с пользователем и ролями одним запросом: путь аутентификации
     *  вызывается на каждый HTTP-запрос, три ленивых SELECT'а — лишние раунды. */
    Optional<AuthSession> findByTokenWithUser(String token);

    Optional<AuthSession> findByToken(String token);

    void delete(AuthSession session);

    void deleteByExpiresAtBefore(Instant now);
}
