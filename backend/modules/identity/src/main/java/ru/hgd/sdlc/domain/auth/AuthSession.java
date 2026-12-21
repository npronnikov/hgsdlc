package ru.hgd.sdlc.domain.auth;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthSession {
    private UUID id;

    private User user;

    private Instant expiresAt;

    private Instant createdAt;
    /** Момент, когда истечение сессии записано в журнал действий; null — событие ещё не записано. */
    private Instant expiredReportedAt;
}
