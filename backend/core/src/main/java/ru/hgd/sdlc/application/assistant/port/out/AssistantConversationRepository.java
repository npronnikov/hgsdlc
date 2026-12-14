package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssistantConversationRepository {
    AssistantConversationEntity save(AssistantConversationEntity conversation);

    /** Active (non-deleted) conversation lookup; soft-deleted rows read as absent (LC-1). */
    Optional<AssistantConversationEntity> findById(UUID id);

    List<AssistantConversationEntity> findByOwnerUserIdOrderByUpdatedAtDesc(UUID ownerUserId);

    /** Soft-delete: sets deleted_at and keeps the row with its messages for audit (LC-1). No-op if already deleted. */
    void deleteById(UUID id);

    default void deleteByIds(Collection<UUID> ids) {
        ids.forEach(this::deleteById);
    }

    /** First page of an owner's conversations of the given kind, newest-first (backward cursor pagination); non-null contextKey narrows to that page context. */
    List<AssistantConversationEntity> findFirstPageByOwnerUserId(UUID ownerUserId, ConversationKind kind, String contextKey, int limit);

    /** Page strictly before the ({@code beforeUpdatedAt}, {@code beforeId}) cursor, newest-first; same kind/contextKey narrowing as the first page. */
    List<AssistantConversationEntity> findPageByOwnerUserIdBefore(
            UUID ownerUserId, ConversationKind kind, String contextKey, Instant beforeUpdatedAt, UUID beforeId, int limit);

    /** Number of conversations owned by a user (active-conversation cap admission, #11). */
    long countByOwnerUserId(UUID ownerUserId);

    /** Count of a user's conversations of the given kind (the cap counts ASSISTANT only, never GATE). */
    long countByOwnerUserIdAndConversationKind(UUID ownerUserId, ConversationKind conversationKind);

    /** Drop gate_conversation_link rows pointing at this conversation (#6: avoid orphaned links FK-violating the next gate-ask). */
    void deleteGateLinksByConversationId(UUID conversationId);

    /** LC-2: soft-delete conversations whose recorded auth session is gone or expired; returns rows marked. */
    int softDeleteByDeadAuthSession(Instant now);

    /** LC-2: soft-delete ASSISTANT conversations inactive since before the cutoff; returns rows marked. */
    int softDeleteInactiveAssistantBefore(Instant cutoff, Instant now);
}
