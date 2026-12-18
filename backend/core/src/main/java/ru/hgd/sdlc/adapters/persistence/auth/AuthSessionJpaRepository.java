package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.auth.AuthSession;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSession, UUID> {
    @org.springframework.data.jpa.repository.Query(
            "select s from AuthSession s join fetch s.user u left join fetch u.roles where s.token = :token")
    Optional<AuthSession> findByTokenWithUser(@org.springframework.data.repository.query.Param("token") String token);

    Optional<AuthSession> findByToken(String token);
    void deleteByToken(String token);
    long deleteByUserId(UUID userId);
    void deleteByExpiresAtBefore(Instant now);

    @Query("select s from AuthSession s join fetch s.user where s.expiresAt <= :now and s.expiredReportedAt is null"
            + " order by s.expiresAt")
    List<AuthSession> findExpiredUnreported(@Param("now") Instant now, Pageable page);

    @Modifying
    @Transactional
    @Query("update AuthSession s set s.expiredReportedAt = :reportedAt where s.id = :id and s.expiredReportedAt is null")
    int markExpiredReported(@Param("id") UUID id, @Param("reportedAt") Instant reportedAt);
}
