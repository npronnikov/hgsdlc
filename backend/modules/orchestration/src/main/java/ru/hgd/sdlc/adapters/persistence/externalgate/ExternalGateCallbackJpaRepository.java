package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCallbackEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalGateCallbackJpaRepository extends JpaRepository<ExternalGateCallbackEntity, UUID> {

    Optional<ExternalGateCallbackEntity> findByExecutionIdAndDedupeKey(UUID executionId, String dedupeKey);

    List<ExternalGateCallbackEntity> findByRunIdOrderByCreatedAtAsc(UUID runId);
}
