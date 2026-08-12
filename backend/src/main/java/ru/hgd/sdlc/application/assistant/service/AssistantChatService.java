package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** DB-only assistant use-case: persistence, owner checks, idempotency, auto-title. Does NOT touch the ACP plugin — controller orchestrates the turn. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantChatService {

    /** Max prior messages re-fed to the agent as context on each new turn. */
    public static final int HISTORY_TURNS_FED = 20;

    public static final int MAX_CONVERSATIONS_PER_USER = 20;

    /** Default page sizes for cursor pagination (overridable via ?limit=). */
    public static final int DEFAULT_CONVERSATION_LIMIT = 50;
    public static final int DEFAULT_MESSAGE_LIMIT = 200;

    // Keyed user message older than this with no agent reply = abandoned turn (crash); retry re-runs the agent instead of staying blocked.
    static final Duration ABANDONED_TURN_THRESHOLD = Duration.ofMinutes(3);

    /** Placeholder title until the first user message renames the conversation. */
    private static final String PLACEHOLDER_TITLE = "New chat";
    /** Max length of an auto-generated title derived from the first user message. */
    private static final int TITLE_MAX_LENGTH = 40;

    private final AssistantConversationRepository conversationRepository;
    private final AssistantChatMessageRepository chatMessageRepository;
    private final AssistantPromptBuilder assistantPromptBuilder;

    // Striped per-owner lock: serialize count-check-save so the cap survives same-owner TOCTOU (#11, single-instance).
    private final ConcurrentMap<UUID, Object> createConversationLocks = new ConcurrentHashMap<>();

    @Transactional(readOnly = true)
    public ConversationPage listConversations(UUID ownerUserId, Integer limit, Cursor before) {
        int pageSize = limit == null ? DEFAULT_CONVERSATION_LIMIT : limit;
        int fetchSize = pageSize + 1;
        List<AssistantConversationEntity> rows = before == null
                ? conversationRepository.findFirstPageByOwnerUserId(ownerUserId, fetchSize)
                : conversationRepository.findPageByOwnerUserIdBefore(ownerUserId, before.at(), before.id(), fetchSize);
        return pageOf(rows, pageSize, c -> new Cursor(c.getUpdatedAt(), c.getId()));
    }

    @Transactional
    public AssistantConversationEntity createConversation(UUID ownerUserId) {
        // Serialize count-check-save per owner: cap must survive same-owner TOCTOU (#11).
        Object lock = createConversationLocks.computeIfAbsent(ownerUserId, k -> new Object());
        synchronized (lock) {
            // The cap counts ASSISTANT conversations only; GATE chats must not exhaust a user's budget.
            long active = conversationRepository.countByOwnerUserIdAndConversationKind(
                    ownerUserId, ConversationKind.ASSISTANT);
            if (active >= MAX_CONVERSATIONS_PER_USER) {
                throw new ConflictException(
                        "Conversation limit reached (" + MAX_CONVERSATIONS_PER_USER
                                + ") — delete an existing conversation first");
            }
            Instant now = Instant.now();
            return conversationRepository.save(AssistantConversationEntity.builder()
                    .id(UUID.randomUUID())
                    .ownerUserId(ownerUserId)
                    .title(PLACEHOLDER_TITLE)
                    .conversationKind(ConversationKind.ASSISTANT)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
        }
    }

    @Transactional(readOnly = true)
    public MessagePage getMessages(UUID conversationId, UUID ownerUserId, Integer limit, Cursor after) {
        requireOwnedConversation(conversationId, ownerUserId);
        int pageSize = limit == null ? DEFAULT_MESSAGE_LIMIT : limit;
        int fetchSize = pageSize + 1;
        List<AssistantChatMessageEntity> rows = after == null
                ? chatMessageRepository.findFirstPageByConversationId(conversationId, fetchSize)
                : chatMessageRepository.findPageByConversationIdAfter(conversationId, after.at(), after.id(), fetchSize);
        return messagePageOf(rows, pageSize);
    }

    @Transactional
    public void deleteConversation(UUID conversationId, UUID ownerUserId) {
        requireOwnedConversation(conversationId, ownerUserId);
        chatMessageRepository.deleteByConversationId(conversationId);
        // #6: drop the gate link too — migration 094 has no FK link->conversation, so leaving it
        // orphans the link and the next gate-ask FK-violates on writeMessage.
        conversationRepository.deleteGateLinksByConversationId(conversationId);
        conversationRepository.deleteById(conversationId);
    }

    // Throws NotFoundException for missing OR not-owned (no cross-tenant leak). Call FIRST so a non-owner can't reset another tenant's dedup.
    @Transactional(readOnly = true)
    public AssistantConversationEntity requireOwnedConversation(UUID conversationId, UUID ownerUserId) {
        AssistantConversationEntity conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NotFoundException("Conversation not found: " + conversationId));
        if (!ownerUserId.equals(conversation.getOwnerUserId())) {
            throw new NotFoundException("Conversation not found: " + conversationId);
        }
        return conversation;
    }

    // Owner-checked then kind-checked: posting into a GATE conversation from the assistant surface would leak
    // messages into the gate agent's history. Reject with ConflictException so the assistant endpoints stay ASSISTANT-only.
    @Transactional(readOnly = true)
    public AssistantConversationEntity requireAssistantKind(UUID conversationId, UUID ownerUserId) {
        AssistantConversationEntity conversation = requireOwnedConversation(conversationId, ownerUserId);
        if (conversation.getConversationKind() != ConversationKind.ASSISTANT) {
            throw new ConflictException("Gate conversations are read-only in the assistant");
        }
        return conversation;
    }

    // Owner-checked rename. Allowed for any kind (an owner may relabel their gate chat). Blank/over-long titles are rejected.
    @Transactional
    public AssistantConversationEntity renameConversation(UUID conversationId, UUID ownerUserId, String title) {
        AssistantConversationEntity conversation = requireOwnedConversation(conversationId, ownerUserId);
        String trimmed = TextUtil.trimToNull(title);
        if (trimmed == null) {
            throw new ValidationException("title must not be blank");
        }
        if (trimmed.length() > 120) {
            throw new ValidationException("title must be at most 120 characters");
        }
        conversation.setTitle(trimmed);
        conversation.setUpdatedAt(Instant.now());
        return conversationRepository.save(conversation);
    }

    @Transactional(readOnly = true)
    public Optional<String> findIdempotentReply(UUID conversationId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(conversationId, idempotencyKey);
    }

    // Persist USER msg before the turn (crash-safe). On key conflict: replay cached success reply, else return empty to re-run (error/abandoned), else throw if in-flight.
    @Transactional
    public Optional<String> persistUserMessage(UUID conversationId, String message, String idempotencyKey) {
        String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();
        String turnId = UUID.randomUUID().toString();
        try {
            chatMessageRepository.saveAndFlush(AssistantChatMessageEntity.builder()
                    .id(UUID.randomUUID())
                    .conversationId(conversationId)
                    .role("user")
                    .content(message)
                    .idempotencyKey(key)
                    .turnId(turnId)
                    .createdAt(Instant.now())
                    .build());
            touchConversationUpdatedAt(conversationId);
            return Optional.empty();
        } catch (ConflictException ex) {
            if (key == null) {
                throw ex;
            }
            Optional<String> successReply = chatMessageRepository
                    .findAgentReplyByConversationIdAndIdempotencyKey(conversationId, key);
            if (successReply.isPresent()) {
                return successReply;
            }
            // No success reply: prior turn failed, is in flight, or was abandoned.
            if (chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(conversationId, key)) {
                return Optional.empty();
            }
            Optional<Instant> userCreatedAt = chatMessageRepository.findKeyedUserCreatedAt(conversationId, key);
            if (userCreatedAt.isPresent()
                    && userCreatedAt.get().isBefore(Instant.now().minus(ABANDONED_TURN_THRESHOLD))) {
                return Optional.empty();
            }
            throw new ConflictException("A turn is already in progress for this conversation");
        }
    }

    /** Persist the agent's reply (or a safe error note) AFTER the turn. */
    @Transactional
    public void saveAgentReply(UUID conversationId, String agentContent, String idempotencyKey) {
        saveAgentReply(conversationId, agentContent, false, idempotencyKey);
    }

    // errorFlag=true marks a turn-failed error note: replay excludes it so a retry re-runs the agent.
    // The reply is stamped with the SAME turnId as the keyed USER message (resolved by idempotencyKey) so replay
    // binds to the exact turn and a later successful turn can never masquerade as this turn's reply.
    @Transactional
    public void saveAgentReply(UUID conversationId, String agentContent, boolean errorFlag, String idempotencyKey) {
        String turnId = resolveTurnId(conversationId, idempotencyKey);
        chatMessageRepository.save(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role("agent")
                .content(agentContent == null ? "" : agentContent)
                .idempotencyKey(null)
                .errorFlag(errorFlag)
                .turnId(turnId)
                .createdAt(Instant.now())
                .build());
        touchConversationUpdatedAt(conversationId);
    }

    private String resolveTurnId(UUID conversationId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        return chatMessageRepository.findKeyedUserTurnId(conversationId, idempotencyKey).orElse(null);
    }

    // includeHistory re-feeds the thread ONLY on a cold/missing/dead ACP session (warm session holds it server-side).
    @Transactional
    public String buildPromptWithHistory(
            UUID conversationId,
            User user,
            ChatContext context,
            boolean includeHistory,
            ContextDedup dedup
    ) {
        AssistantConversationEntity conversation = requireOwnedConversation(conversationId, user.getId());
        List<AssistantChatMessageEntity> recent = chatMessageRepository
                .findTop20ByConversationIdOrderByCreatedAtDesc(conversationId);
        List<AssistantChatMessageEntity> chronological = reverse(recent);

        maybeSetTitleFromFirstMessage(conversation, chronological, context.message());

        List<AssistantChatMessageEntity> historyForPrompt = includeHistory ? chronological : Collections.emptyList();
        AssistantPromptBuilder.BuildResult built = assistantPromptBuilder
                .buildWithCounts(historyForPrompt, context, user, dedup);
        log.debug("assistant_prompt_build conv={} inlined={} deduped={}",
                conversationId, built.inlinedBlocks(), built.dedupedBlocks());
        return built.prompt();
    }

    private void maybeSetTitleFromFirstMessage(
            AssistantConversationEntity conversation,
            List<AssistantChatMessageEntity> history,
            String message
    ) {
        if (!history.isEmpty()) {
            return;
        }
        String titleSource = TextUtil.trimToNull(message);
        if (titleSource == null || !PLACEHOLDER_TITLE.equals(conversation.getTitle())) {
            return;
        }
        conversation.setTitle(TextUtil.truncate(titleSource, TITLE_MAX_LENGTH));
        conversation.setUpdatedAt(Instant.now());
        conversationRepository.save(conversation);
    }

    private void touchConversationUpdatedAt(UUID conversationId) {
        conversationRepository.findById(conversationId).ifPresent(c -> {
            c.setUpdatedAt(Instant.now());
            conversationRepository.save(c);
        });
    }

    private static List<AssistantChatMessageEntity> reverse(List<AssistantChatMessageEntity> src) {
        if (src == null || src.isEmpty()) {
            return Collections.emptyList();
        }
        List<AssistantChatMessageEntity> copy = new ArrayList<>(src);
        Collections.reverse(copy);
        return copy;
    }

    private ConversationPage pageOf(
            List<AssistantConversationEntity> rows, int pageSize,
            java.util.function.Function<AssistantConversationEntity, Cursor> cursorFn) {
        boolean hasMore = rows.size() > pageSize;
        List<AssistantConversationEntity> page = hasMore ? rows.subList(0, pageSize) : rows;
        Cursor next = (hasMore && !page.isEmpty()) ? cursorFn.apply(page.get(page.size() - 1)) : null;
        return new ConversationPage(page, next);
    }

    private MessagePage messagePageOf(List<AssistantChatMessageEntity> rows, int pageSize) {
        boolean hasMore = rows.size() > pageSize;
        List<AssistantChatMessageEntity> page = hasMore ? rows.subList(0, pageSize) : rows;
        Cursor next = (hasMore && !page.isEmpty())
                ? new Cursor(page.get(page.size() - 1).getCreatedAt(), page.get(page.size() - 1).getId())
                : null;
        return new MessagePage(page, next);
    }

    /** Conversation list item returned by {@link #listConversations}. */
    public record ConversationSummary(UUID id, String title, Instant updatedAt) {}

    /** Opaque pagination cursor: a (timestamp, id) compound key. */
    public record Cursor(Instant at, UUID id) {}

    public record ConversationPage(List<AssistantConversationEntity> rows, Cursor nextCursor) {}

    public record MessagePage(List<AssistantChatMessageEntity> rows, Cursor nextCursor) {}
}
