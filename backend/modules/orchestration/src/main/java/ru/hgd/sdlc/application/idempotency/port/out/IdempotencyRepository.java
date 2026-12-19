package ru.hgd.sdlc.application.idempotency.port.out;

import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyRepository {
    Optional<IdempotencyRecord> findById(UUID id);

    Optional<IdempotencyRecord> findByIdempotencyKeyAndScope(String idempotencyKey, String scope);

    /** Reserves a scoped key in the caller's transaction; returns false if the key already exists. */
    boolean reserveInCurrentTransaction(IdempotencyRecord reservation);

    Optional<Integer> findOperationStatus(UUID id);

    void completeOperation(IdempotencyRecord receipt, int responseStatus);

    Instant databaseNow();

    /** Deletes one bounded batch of completed receipts at or before the retention cutoff. */
    int deleteCompletedBefore(Instant cutoff, int limit);

    IdempotencyRecord saveAndFlush(IdempotencyRecord record);

}
