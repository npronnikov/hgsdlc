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

    @Column(nullable = false, unique = true, length = 255)
    private String token;

    @Column(nullable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private Instant createdAt;

    static AuthSessionPersistenceEntity fromDomain(AuthSession session, UserPersistenceEntity user) {
        AuthSessionPersistenceEntity entity = new AuthSessionPersistenceEntity();
        entity.id = session.getId();
        entity.user = user;
        entity.token = session.getToken();
        entity.expiresAt = session.getExpiresAt();
        entity.createdAt = session.getCreatedAt();
        return entity;
    }

    public AuthSession toDomain() {
        return AuthSession.builder().id(id).user(user.toDomain()).token(token)
                .expiresAt(expiresAt).createdAt(createdAt).build();
    }
}
