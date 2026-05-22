package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    @Query("""
            select l.gateId as gateId, c.id as conversationId, c.title as title
            from GateConversationLink l
            join AssistantConversationEntity c on c.id = l.conversationId
            where l.gateId in :gateIds and c.deletedAt is null
            """)
    List<GateChatInfoRow> findActiveChatInfoByGateIds(@Param("gateIds") Collection<UUID> gateIds);

    interface GateChatInfoRow {
        UUID getGateId();

        UUID getConversationId();

        String getTitle();
    }
}
