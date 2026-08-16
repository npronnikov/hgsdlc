package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;

import java.util.List;
import java.util.UUID;

public interface AssistantProposalJpaRepository extends JpaRepository<AssistantProposalEntity, UUID> {
    List<AssistantProposalEntity> findByOwnerUserIdAndConversationIdOrderByCreatedAtAsc(UUID ownerUserId, UUID conversationId);

    @Query("""
            select p from AssistantProposalEntity p
            where p.ownerUserId = :ownerUserId and p.status = :status
              and exists (
                  select c.id from AssistantConversationEntity c
                  where c.id = p.conversationId and c.deletedAt is null
              )
            order by p.createdAt asc
            """)
    List<AssistantProposalEntity> findPendingByOwnerUserIdWithLiveConversation(
            @Param("ownerUserId") UUID ownerUserId,
            @Param("status") ProposalStatus status);
}
