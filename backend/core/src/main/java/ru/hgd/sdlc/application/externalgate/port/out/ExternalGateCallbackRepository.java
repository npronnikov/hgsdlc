package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalGateCallbackEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Журнал результатов generic-колбеков /callback/{runId}/{gateId}. */
public interface ExternalGateCallbackRepository {

    ExternalGateCallbackEntity save(ExternalGateCallbackEntity entity);

    Optional<ExternalGateCallbackEntity> findByExecutionIdAndDedupeKey(UUID executionId, String dedupeKey);

    List<ExternalGateCallbackEntity> findByRunId(UUID runId);
}
