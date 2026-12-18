package ru.hgd.sdlc.application.externalgate.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The terminal callback slot introduced by the worker execution v2 schema. */
public interface OwnedExternalGateCallbackRepository {
    Instant databaseNow();

    Optional<UUID> findRunId(UUID executionId);

    Optional<String> findResult(UUID executionId);

    boolean saveFirstResult(UUID executionId, UUID exchangeId, String resultJson);
}
