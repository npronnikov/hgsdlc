package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalGateExchangeJpaRepository extends JpaRepository<ExternalGateExchangeEntity, UUID> {
    List<ExternalGateExchangeEntity> findByExecutionIdOrderBySequenceNoAsc(UUID executionId);

    Optional<ExternalGateExchangeEntity> findFirstByExecutionIdOrderBySequenceNoAsc(UUID executionId);

    Optional<ExternalGateExchangeEntity> findByExecutionIdAndDirectionAndDedupeKey(
            UUID executionId,
            ExternalGateExchangeDirection direction,
            String dedupeKey);

    List<ExternalGateExchangeEntity> findByExecutionIdOrderBySequenceNoDesc(UUID executionId);

    @Query("select coalesce(max(e.sequenceNo), 0) from ExternalGateExchangeEntity e"
            + " where e.executionId = :executionId")
    int findMaxSequenceNo(@Param("executionId") UUID executionId);
}
