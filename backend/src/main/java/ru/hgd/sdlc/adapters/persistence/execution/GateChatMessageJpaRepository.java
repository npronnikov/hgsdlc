package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.GateChatMessageEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface GateChatMessageJpaRepository extends JpaRepository<GateChatMessageEntity, UUID> {
    List<GateChatMessageEntity> findByGateIdOrderByCreatedAtAsc(UUID gateId);

    void deleteByGateIdIn(Collection<UUID> gateIds);
}
