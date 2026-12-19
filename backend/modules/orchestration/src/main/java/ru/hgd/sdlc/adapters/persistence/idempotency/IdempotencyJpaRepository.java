package ru.hgd.sdlc.adapters.persistence.idempotency;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyJpaRepository extends JpaRepository<IdempotencyRecord, UUID> {
    String INSERT_RESERVATION = """
            INSERT INTO idempotency_keys (id, idempotency_key, scope, request_hash, created_at, actor_user_id)
            VALUES (:id, :idempotencyKey, :scope, :requestHash, :createdAt, :actorUserId)
            """;

    @Modifying
    @Query(value = INSERT_RESERVATION + "ON CONFLICT (idempotency_key, scope) DO NOTHING", nativeQuery = true)
    int insertReservation(
            @Param("id") UUID id,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("scope") String scope,
            @Param("requestHash") String requestHash,
            @Param("createdAt") Instant createdAt,
            @Param("actorUserId") UUID actorUserId);

    @Modifying
    @Query(value = INSERT_RESERVATION + "ON CONFLICT DO NOTHING", nativeQuery = true)
    int insertReservationH2(
            @Param("id") UUID id,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("scope") String scope,
            @Param("requestHash") String requestHash,
            @Param("createdAt") Instant createdAt,
            @Param("actorUserId") UUID actorUserId);

    @Query(value = "SELECT response_status FROM idempotency_keys WHERE id = :id", nativeQuery = true)
    Optional<Integer> findOperationStatus(@Param("id") UUID id);

    @Modifying
    @Query(value = "UPDATE idempotency_keys SET response_status = :status WHERE id = :id", nativeQuery = true)
    int updateOperationStatus(@Param("id") UUID id, @Param("status") int status);

    @Modifying
    @Query(value = """
            DELETE FROM idempotency_keys WHERE id IN (
                SELECT id FROM idempotency_keys
                WHERE completed_at <= :cutoff
                ORDER BY completed_at, id
                LIMIT :limit
            )
            """, nativeQuery = true)
    int deleteCompletedBefore(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    Optional<IdempotencyRecord> findByIdempotencyKeyAndScope(String idempotencyKey, String scope);
}
