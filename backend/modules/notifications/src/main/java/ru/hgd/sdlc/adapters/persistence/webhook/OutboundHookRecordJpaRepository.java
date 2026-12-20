package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface OutboundHookRecordJpaRepository extends JpaRepository<OutboundHookRecordEntity, UUID> {
    List<OutboundHookRecordEntity> findByRunIdOrderByFiredAtDesc(UUID runId);
    @Query("SELECT DISTINCT r.runId FROM OutboundHookRecordEntity r WHERE r.hookId = :hookId")
    Set<UUID> findRunIdsByHookId(UUID hookId);
}
