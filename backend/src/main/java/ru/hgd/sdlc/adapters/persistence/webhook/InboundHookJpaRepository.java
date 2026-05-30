package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.webhook.InboundHookEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InboundHookJpaRepository extends JpaRepository<InboundHookEntity, UUID> {
    Optional<InboundHookEntity> findByName(String name);
    List<InboundHookEntity> findAllByOrderByCreatedAtDesc();
}
