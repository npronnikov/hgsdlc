package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.webhook.RunInboundHookEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunInboundHookJpaRepository extends JpaRepository<RunInboundHookEntity, UUID> {
    Optional<RunInboundHookEntity> findByRunIdAndHookId(UUID runId, UUID hookId);
    List<RunInboundHookEntity> findByRunIdOrderByUpdatedAtDesc(UUID runId);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
