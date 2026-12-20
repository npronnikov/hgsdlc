package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboundHookJpaRepository extends JpaRepository<OutboundHookEntity, UUID> {
    @Query(value = "SELECT * FROM outbound_hook WHERE project_id = :projectId AND id = :id FOR UPDATE", nativeQuery = true)
    Optional<OutboundHookEntity> findForUpdate(UUID projectId, UUID id);
    Optional<OutboundHookEntity> findByProjectIdAndName(UUID projectId, String name);
    List<OutboundHookEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);
    List<OutboundHookEntity> findByProjectIdAndEvent(UUID projectId, WebhookEvent event);
}
