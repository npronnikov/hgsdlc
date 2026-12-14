package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantChatMessageRepository {
    AssistantChatMessageEntity save(AssistantChatMessageEntity message);

    // Force-flush so a (conversation_id, idempotency_key) UNIQUE violation surfaces synchronously and is translated to ConflictException here.
    AssistantChatMessageEntity saveAndFlush(AssistantChatMessageEntity message);

    List<AssistantChatMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    List<AssistantChatMessageEntity> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId);

    // Idempotency replay: prior SUCCESS agent reply for the turn keyed by idempotencyKey; error-flagged replies excluded so retry re-runs the agent.
    Optional<String> findAgentReplyByConversationIdAndIdempotencyKey(UUID conversationId, String idempotencyKey);

    // createdAt of the keyed USER message; distinguishes in-flight (recent) from abandoned (stale, e.g. crash-orphaned row).
    Optional<Instant> findKeyedUserCreatedAt(UUID conversationId, String idempotencyKey);

    // turnId stored on the keyed USER message; stamped onto the matching AGENT reply so replay is bound to the exact turn.
    Optional<String> findKeyedUserTurnId(UUID conversationId, String idempotencyKey);

    // True if a prior keyed turn ended in a flagged error — retry may re-run immediately (no in-flight turn to race).
    boolean hasErrorAgentReplyByIdempotencyKey(UUID conversationId, String idempotencyKey);

    /** LC-3: first page = the newest N messages of a conversation, rows newest-first. */
    List<AssistantChatMessageEntity> findFirstPageByConversationId(UUID conversationId, int limit);

    /** LC-3: page strictly before the ({@code beforeCreatedAt}, {@code beforeId}) cursor, rows newest-first. */
    List<AssistantChatMessageEntity> findPageByConversationIdBefore(
            UUID conversationId, Instant beforeCreatedAt, UUID beforeId, int limit);
}
