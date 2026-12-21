package ru.hgd.sdlc.adapters.persistence.auth;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import ru.hgd.sdlc.domain.auth.AuthSession;

import java.time.Instant;
import java.util.UUID;

@Entity(name = "AuthSession")
@Table(name = "sessions")
@Getter
@NoArgsConstructor
public class AuthSessionPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false)
    private UserPersistenceEntity user;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(nullable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private Instant createdAt;

    /** Момент, когда истечение сессии записано в журнал действий; null — событие ещё не записано. */
    @Column(name = "expired_reported_at")
    private Instant expiredReportedAt;

    static AuthSessionPersistenceEntity fromDomain(AuthSession session, UserPersistenceEntity user, String tokenHash) {
        AuthSessionPersistenceEntity entity = new AuthSessionPersistenceEntity();
        entity.id = session.getId();
        entity.user = user;
        entity.tokenHash = tokenHash;
        entity.expiresAt = session.getExpiresAt();
        entity.createdAt = session.getCreatedAt();
        return entity;
    }

    public AuthSession toDomain() {
        return AuthSession.builder().id(id).user(user.toDomain())
                .expiresAt(expiresAt).createdAt(createdAt).expiredReportedAt(expiredReportedAt).build();
    }
}
