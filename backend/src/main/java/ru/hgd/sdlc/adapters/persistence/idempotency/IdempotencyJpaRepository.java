package ru.hgd.sdlc.adapters.persistence.idempotency;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyJpaRepository extends JpaRepository<IdempotencyRecord, UUID> {
    Optional<IdempotencyRecord> findByIdempotencyKeyAndScope(String idempotencyKey, String scope);
}
