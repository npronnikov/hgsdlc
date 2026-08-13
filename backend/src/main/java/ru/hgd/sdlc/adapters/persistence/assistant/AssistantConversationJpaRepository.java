package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AssistantConversationJpaRepository extends JpaRepository<AssistantConversationEntity, UUID> {
    List<AssistantConversationEntity> findByOwnerUserIdOrderByUpdatedAtDesc(UUID ownerUserId);

    long countByOwnerUserId(UUID ownerUserId);

    // Only ASSISTANT conversations count toward the per-user cap; GATE chats are free.
    long countByOwnerUserIdAndConversationKind(UUID ownerUserId, ConversationKind conversationKind);

    @Query("select c from AssistantConversationEntity c where c.ownerUserId = :owner "
            + "order by c.updatedAt desc, c.id desc")
    List<AssistantConversationEntity> findFirstPageByOwnerUserId(
            @Param("owner") UUID ownerUserId, Pageable pageable);

    @Query("select c from AssistantConversationEntity c where c.ownerUserId = :owner "
            + "and (c.updatedAt < :before or (c.updatedAt = :before and c.id < :beforeId)) "
            + "order by c.updatedAt desc, c.id desc")
    List<AssistantConversationEntity> findPageByOwnerUserIdBefore(
            @Param("owner") UUID ownerUserId,
            @Param("before") Instant beforeUpdatedAt,
            @Param("beforeId") UUID beforeId,
            Pageable pageable);
}
