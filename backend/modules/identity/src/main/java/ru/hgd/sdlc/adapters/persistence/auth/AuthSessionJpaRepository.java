package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSessionPersistenceEntity, UUID> {
    @Query("select s from AuthSession s join fetch s.user u left join fetch u.roles where s.tokenHash = :tokenHash")
    Optional<AuthSessionPersistenceEntity> findByTokenHashWithUser(@Param("tokenHash") String tokenHash);

    Optional<AuthSessionPersistenceEntity> findByTokenHash(String tokenHash);
    void deleteByUserId(UUID userId);

    @Modifying
    @Query(value = """
            DELETE FROM sessions
            WHERE id IN (
                SELECT id FROM sessions
                WHERE expires_at < :cutoff
                ORDER BY expires_at, id
                LIMIT :limit
            )
            AND expires_at < :cutoff
            """, nativeQuery = true)
    int deleteExpired(@Param("cutoff") Instant cutoff, @Param("limit") int limit);
}
