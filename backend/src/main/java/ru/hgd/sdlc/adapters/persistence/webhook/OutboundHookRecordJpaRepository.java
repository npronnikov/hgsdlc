package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface OutboundHookRecordJpaRepository extends JpaRepository<OutboundHookRecordEntity, UUID> {
    List<OutboundHookRecordEntity> findByRunIdOrderByFiredAtDesc(UUID runId);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
