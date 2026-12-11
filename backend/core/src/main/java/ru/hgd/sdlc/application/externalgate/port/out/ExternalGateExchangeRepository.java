package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalGateExchangeRepository {
    ExternalGateExchangeEntity save(ExternalGateExchangeEntity entity);

    Optional<ExternalGateExchangeEntity> findById(UUID id);

    List<ExternalGateExchangeEntity> findByExecutionIdOrderBySequenceNo(UUID executionId);

    Optional<ExternalGateExchangeEntity> findFirstByExecutionId(UUID executionId);

    List<ExternalGateExchangeEntity> findByExecutionIdOrderBySequenceNoDesc(UUID executionId);

    Optional<ExternalGateExchangeEntity> findDuplicate(UUID executionId, ExternalGateExchangeDirection direction, String dedupeKey);

    int findMaxSequenceNo(UUID executionId);

    void deleteById(UUID id);
}
