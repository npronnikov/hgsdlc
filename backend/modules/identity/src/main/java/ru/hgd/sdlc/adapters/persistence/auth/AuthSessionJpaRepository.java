package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSessionPersistenceEntity, UUID> {
    @org.springframework.data.jpa.repository.Query(
            "select s from AuthSession s join fetch s.user u left join fetch u.roles where s.token = :token")
    Optional<AuthSessionPersistenceEntity> findByTokenWithUser(@org.springframework.data.repository.query.Param("token") String token);

    Optional<AuthSessionPersistenceEntity> findByToken(String token);
    void deleteByToken(String token);
    void deleteByUserId(UUID userId);
    void deleteByExpiresAtBefore(Instant now);
}
