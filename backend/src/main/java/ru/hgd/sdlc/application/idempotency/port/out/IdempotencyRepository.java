package ru.hgd.sdlc.application.idempotency.port.out;

import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyRepository {
    Optional<IdempotencyRecord> findById(UUID id);

    Optional<IdempotencyRecord> findByIdempotencyKeyAndScope(String idempotencyKey, String scope);

    IdempotencyRecord save(IdempotencyRecord record);

    IdempotencyRecord saveAndFlush(IdempotencyRecord record);

    void delete(IdempotencyRecord record);
}
