package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantConversationJpaRepository extends JpaRepository<AssistantConversationEntity, UUID> {
    List<AssistantConversationEntity> findByOwnerUserIdOrderByUpdatedAtDesc(UUID ownerUserId);

    Optional<AssistantConversationEntity> findByGateId(UUID gateId);

    void deleteByGateIdIn(Collection<UUID> gateIds);
}
