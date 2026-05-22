package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantConversationJpaRepository extends JpaRepository<AssistantConversationEntity, UUID> {
    Optional<AssistantConversationEntity> findByIdAndDeletedAtIsNull(UUID id);

    List<AssistantConversationEntity> findByOwnerUserIdAndDeletedAtIsNullOrderByUpdatedAtDesc(UUID ownerUserId);

    long countByOwnerUserIdAndDeletedAtIsNull(UUID ownerUserId);

    long countByOwnerUserIdAndConversationKindAndDeletedAtIsNull(UUID ownerUserId, ConversationKind conversationKind);

    @Query("select c from AssistantConversationEntity c where c.ownerUserId = :owner and c.deletedAt is null "
            + "and c.conversationKind = :kind "
            + "and (:contextKey is null or c.contextKey = :contextKey) "
            + "order by c.updatedAt desc, c.id desc")
    List<AssistantConversationEntity> findFirstPageByOwnerUserId(
            @Param("owner") UUID ownerUserId,
            @Param("kind") ConversationKind kind,
            @Param("contextKey") String contextKey,
            Pageable pageable);

    @Query("select c from AssistantConversationEntity c where c.ownerUserId = :owner and c.deletedAt is null "
            + "and c.conversationKind = :kind "
            + "and (:contextKey is null or c.contextKey = :contextKey) "
            + "and (c.updatedAt < :before or (c.updatedAt = :before and c.id < :beforeId)) "
            + "order by c.updatedAt desc, c.id desc")
    List<AssistantConversationEntity> findPageByOwnerUserIdBefore(
            @Param("owner") UUID ownerUserId,
            @Param("kind") ConversationKind kind,
            @Param("contextKey") String contextKey,
            @Param("before") Instant beforeUpdatedAt,
            @Param("beforeId") UUID beforeId,
            Pageable pageable);

    @Modifying
    @Query("update AssistantConversationEntity c set c.deletedAt = :now "
            + "where c.deletedAt is null and c.authSessionId is not null "
            + "and not exists (select s.id from AuthSession s where s.id = c.authSessionId and s.expiresAt > :now)")
    int softDeleteByDeadAuthSession(@Param("now") Instant now);

    @Modifying
    @Query("update AssistantConversationEntity c set c.deletedAt = :now "
            + "where c.deletedAt is null and c.conversationKind = :kind and c.updatedAt < :cutoff")
    int softDeleteInactiveBefore(
            @Param("now") Instant now,
            @Param("cutoff") Instant cutoff,
            @Param("kind") ConversationKind kind);
}
