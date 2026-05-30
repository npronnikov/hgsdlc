package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboundHookJpaRepository extends JpaRepository<OutboundHookEntity, UUID> {
    Optional<OutboundHookEntity> findByName(String name);
    List<OutboundHookEntity> findAllByOrderByCreatedAtDesc();
    List<OutboundHookEntity> findByIdInAndEvent(List<UUID> ids, WebhookEvent event);
}
