package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantChatMessageJpaRepository extends JpaRepository<AssistantChatMessagePersistenceEntity, UUID> {
    List<AssistantChatMessagePersistenceEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    List<AssistantChatMessagePersistenceEntity> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId);

    @Query("select a.content from AssistantChatMessageEntity a "
            + "where a.conversationId = :cid and a.role = 'agent' "
            + "and (a.errorFlag is null or a.errorFlag = false) "
            + "and a.turnId = (select u.turnId from AssistantChatMessageEntity u "
            + "where u.conversationId = :cid and u.role = 'user' and u.idempotencyKey = :key) "
            + "order by a.createdAt asc")
    List<String> findAgentReplyByConversationIdAndIdempotencyKey(
            @Param("cid") UUID conversationId, @Param("key") String idempotencyKey);

    @Query("select u.createdAt from AssistantChatMessageEntity u "
            + "where u.conversationId = :cid and u.role = 'user' and u.idempotencyKey = :key")
    Optional<Instant> findKeyedUserCreatedAt(
            @Param("cid") UUID conversationId, @Param("key") String idempotencyKey);

    @Query("select u.turnId from AssistantChatMessageEntity u "
            + "where u.conversationId = :cid and u.role = 'user' and u.idempotencyKey = :key")
    Optional<String> findKeyedUserTurnId(
            @Param("cid") UUID conversationId, @Param("key") String idempotencyKey);

    @Query("select count(a) > 0 from AssistantChatMessageEntity a "
            + "where a.conversationId = :cid and a.role = 'agent' and a.errorFlag = true "
            + "and a.turnId = (select u.turnId from AssistantChatMessageEntity u "
            + "where u.conversationId = :cid and u.role = 'user' and u.idempotencyKey = :key)")
    boolean hasErrorAgentReplyByIdempotencyKey(
            @Param("cid") UUID conversationId, @Param("key") String idempotencyKey);

    @Query("select m from AssistantChatMessageEntity m where m.conversationId = :cid "
            + "order by m.createdAt desc, m.id desc")
    List<AssistantChatMessagePersistenceEntity> findFirstPageByConversationId(
            @Param("cid") UUID conversationId, Pageable pageable);

    @Query("select m from AssistantChatMessageEntity m where m.conversationId = :cid "
            + "and (m.createdAt < :before or (m.createdAt = :before and m.id < :beforeId)) "
            + "order by m.createdAt desc, m.id desc")
    List<AssistantChatMessagePersistenceEntity> findPageByConversationIdBefore(
            @Param("cid") UUID conversationId,
            @Param("before") Instant beforeCreatedAt,
            @Param("beforeId") UUID beforeId,
            Pageable pageable);
}
