package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSessionPersistenceEntity, UUID> {
    @Query("select s from AuthSession s join fetch s.user u left join fetch u.roles where s.tokenHash = :tokenHash")
    Optional<AuthSessionPersistenceEntity> findByTokenHashWithUser(@Param("tokenHash") String tokenHash);

    Optional<AuthSessionPersistenceEntity> findByTokenHash(String tokenHash);
    long deleteByUserId(UUID userId);

    // истечение сессии, ещё не записанное в журнал действий, не удаляется: событие пишет плановая проверка
    @Modifying
    @Query(value = """
            DELETE FROM sessions
            WHERE id IN (
                SELECT id FROM sessions
                WHERE expires_at < :cutoff
                  AND expired_reported_at IS NOT NULL
                ORDER BY expires_at, id
                LIMIT :limit
            )
            AND expires_at < :cutoff
            AND expired_reported_at IS NOT NULL
            """, nativeQuery = true)
    int deleteExpired(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    @Query("select s from AuthSession s join fetch s.user where s.expiresAt <= :now and s.expiredReportedAt is null"
            + " order by s.expiresAt")
    List<AuthSessionPersistenceEntity> findExpiredUnreported(@Param("now") Instant now, Pageable page);

    @Modifying
    @Transactional
    @Query("update AuthSession s set s.expiredReportedAt = :reportedAt where s.id = :id and s.expiredReportedAt is null")
    int markExpiredReported(@Param("id") UUID id, @Param("reportedAt") Instant reportedAt);
}
