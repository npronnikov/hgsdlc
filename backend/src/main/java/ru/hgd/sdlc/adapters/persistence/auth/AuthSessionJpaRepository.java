package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.auth.AuthSession;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSession, UUID> {
    Optional<AuthSession> findByToken(String token);
    void deleteByToken(String token);
    void deleteByExpiresAtBefore(Instant now);
}
