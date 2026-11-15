package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.auth.AuthSession;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSession, UUID> {
    @org.springframework.data.jpa.repository.Query(
            "select s from AuthSession s join fetch s.user u left join fetch u.roles where s.token = :token")
    Optional<AuthSession> findByTokenWithUser(@org.springframework.data.repository.query.Param("token") String token);

    Optional<AuthSession> findByToken(String token);
    void deleteByToken(String token);
    void deleteByUserId(UUID userId);
    void deleteByExpiresAtBefore(Instant now);
}
