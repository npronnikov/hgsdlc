package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.webhook.RunOutboundHookEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface RunOutboundHookJpaRepository extends JpaRepository<RunOutboundHookEntity, UUID> {
    List<RunOutboundHookEntity> findByRunId(UUID runId);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
