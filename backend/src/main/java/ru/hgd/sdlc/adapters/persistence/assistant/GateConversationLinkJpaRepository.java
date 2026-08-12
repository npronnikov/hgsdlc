package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.GateConversationLink;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// Execution-owned link repo; lives here because GateChatStoreImpl bridges execution and assistant tables.
public interface GateConversationLinkJpaRepository extends JpaRepository<GateConversationLink, UUID> {

    Optional<GateConversationLink> findByGateId(UUID gateId);

    List<GateConversationLink> findByGateIdIn(Collection<UUID> gateIds);

    // #6: drop orphaned links when an assistant conversation is deleted.
    void deleteByConversationId(UUID conversationId);
}
