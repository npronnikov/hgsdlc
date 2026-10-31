package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboundHookJpaRepository extends JpaRepository<OutboundHookEntity, UUID> {
    Optional<OutboundHookEntity> findByProjectIdAndName(UUID projectId, String name);
    List<OutboundHookEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);
    List<OutboundHookEntity> findByProjectIdAndEvent(UUID projectId, WebhookEvent event);
}
