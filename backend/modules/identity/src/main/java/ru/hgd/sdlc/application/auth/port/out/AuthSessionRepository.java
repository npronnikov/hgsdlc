package ru.hgd.sdlc.application.auth.port.out;

import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.application.auth.port.in.SessionIdentityQueries;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionRepository extends SessionIdentityQueries {
    AuthSession save(AuthSession session, String rawToken);

    /** Сессия с пользователем и ролями одним запросом: путь аутентификации
     *  вызывается на каждый HTTP-запрос, три ленивых SELECT'а — лишние раунды. */
    Optional<AuthSession> findByTokenWithUser(String token);

    void delete(AuthSession session);

    /** Все сессии пользователя: disable/delete/смена пароля отзывают входы немедленно. Возвращает число отозванных. */
    long deleteByUserId(UUID userId);

    /** Сессии с истёкшим сроком, чьё истечение ещё не записано в журнал, — не больше {@code limit}, старые раньше. */
    List<AuthSession> findExpiredUnreported(Instant now, int limit);

    /** Отмечает истечение сессии записанным; false — его уже записал другой запрос или узел. */
    boolean markExpiredReported(UUID sessionId, Instant reportedAt);

    /** Удаляет пакет истёкших сессий, чьё истечение уже записано в журнал действий. */
    int deleteExpired(Instant cutoff, int limit);
}
