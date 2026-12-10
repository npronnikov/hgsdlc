package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** DB-only assistant use-case: persistence, owner checks, idempotency, auto-title. Does NOT touch the ACP plugin — controller orchestrates the turn. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantChatService {

    /** Max prior messages re-fed to the agent as context on each new turn. */
    public static final int HISTORY_TURNS_FED = 20;

    public static final int MAX_CONVERSATIONS_PER_USER = 20;

    /** LC-4 input caps — enforced before any persist/fetch/ACP work. */
    public static final int MAX_MESSAGE_BYTES = 32 * 1024;
    public static final int MAX_ENTITY_IDS = 50;
    public static final int MAX_MODEL_ID_LENGTH = 200;
    public static final int MAX_CONTEXT_KEY_LENGTH = 120;

    /** Default page sizes for cursor pagination (overridable via ?limit=). */
    public static final int DEFAULT_CONVERSATION_LIMIT = 50;
    public static final int DEFAULT_MESSAGE_LIMIT = 200;

    // Keyed user message older than this with no agent reply = abandoned turn (crash); retry re-runs the agent instead of staying blocked.
    static final Duration ABANDONED_TURN_THRESHOLD = Duration.ofMinutes(3);

    /** Placeholder title until the first user message renames the conversation. */
    private static final String PLACEHOLDER_TITLE = "New chat";
    /** Max length of an auto-generated title derived from the first user message. */
    private static final int TITLE_MAX_LENGTH = 40;

    private static final java.util.regex.Pattern CONTEXT_KEY_PATTERN =
            java.util.regex.Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9:_-]*$");

    private final AssistantConversationRepository conversationRepository;
    private final AssistantChatMessageRepository chatMessageRepository;
    private final AssistantPromptBuilder assistantPromptBuilder;
    private final AuthSessionRepository authSessionRepository;
    private final AssistantChatProperties chatProperties;
    private final AssistantProposalService assistantProposalService;
    @Autowired(required = false)
    private AssistantConversationOwnerStore conversationOwners;
    @Autowired(required = false)
    private AssistantConversationCleanup ownedCleanup;

    // Striped per-owner lock: serialize count-check-save so the cap survives same-owner TOCTOU (#11, single-instance).
    // Fixed preallocated stripe array instead of a per-key map — the old ConcurrentMap<UUID,Object> grew by one
    // monitor per distinct owner with no removal path and outlived user deletion (leak wf_68069663 #8). The same
    // owner always maps to the same stripe → mutual exclusion per owner is preserved; distinct owners occasionally
    // share a stripe, which only over-serializes and costs no memory.
    static final int LOCK_STRIPE_COUNT = 64;
    private final Object[] createConversationLockStripes = preallocateLockStripes();

    private static Object[] preallocateLockStripes() {
        Object[] stripes = new Object[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }

    @Transactional(readOnly = true)
    public ConversationPage listConversations(UUID ownerUserId, Integer limit, Cursor before, String contextKey) {
        String key = TextUtil.trimToNull(contextKey);
        int pageSize = limit == null ? DEFAULT_CONVERSATION_LIMIT : limit;
        int fetchSize = pageSize + 1;
        List<AssistantConversationEntity> rows = before == null
                ? conversationRepository.findFirstPageByOwnerUserId(ownerUserId, ConversationKind.ASSISTANT, key, fetchSize)
                : conversationRepository.findPageByOwnerUserIdBefore(
                        ownerUserId, ConversationKind.ASSISTANT, key, before.at(), before.id(), fetchSize);
        return pageOf(rows, pageSize, c -> new Cursor(c.getUpdatedAt(), c.getId()));
    }

    // LC-2: the chat is bound to the caller's auth session (bearer token) so the sweep can retire it
    // when that session expires or is revoked; a null/unknown token simply leaves the chat unbound.
    @Transactional
    public AssistantConversationEntity createConversation(UUID ownerUserId, String authToken, String contextKey) {
        String key = requireValidContextKey(contextKey);
        // Serialize count-check-save per owner: cap must survive same-owner TOCTOU (#11).
        // Stripe = floorMod(hash, N): constant memory, same owner → same stripe (leak fix wf_68069663 #8).
        Object lock = createConversationLockStripes[
                Math.floorMod(ownerUserId.hashCode(), LOCK_STRIPE_COUNT)];
        synchronized (lock) {
            // The cap counts ASSISTANT conversations only; GATE chats must not exhaust a user's budget.
            long active = conversationRepository.countByOwnerUserIdAndConversationKind(
                    ownerUserId, ConversationKind.ASSISTANT);
            if (active >= MAX_CONVERSATIONS_PER_USER) {
                throw new ConflictException(
                        "Conversation limit reached (" + MAX_CONVERSATIONS_PER_USER
                                + ") — delete an existing conversation first");
            }
            UUID authSessionId = authSessionRepository.findByToken(authToken)
                    .map(AuthSession::getId)
                    .orElse(null);
            Instant now = Instant.now();
            return conversationRepository.save(AssistantConversationEntity.builder()
                    .id(UUID.randomUUID())
                    .ownerUserId(ownerUserId)
                    .title(PLACEHOLDER_TITLE)
                    .conversationKind(ConversationKind.ASSISTANT)
                    .contextKey(key)
                    .authSessionId(authSessionId)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
        }
    }

    // contextKey wire contract: <=120 chars, ^[a-zA-Z0-9][a-zA-Z0-9:_-]*$; blank reads as absent.
    private static String requireValidContextKey(String raw) {
        String key = TextUtil.trimToNull(raw);
        if (key == null) {
            return null;
        }
        if (key.length() > MAX_CONTEXT_KEY_LENGTH) {
            throw new ValidationException("context_key must be at most " + MAX_CONTEXT_KEY_LENGTH + " characters");
        }
        if (!CONTEXT_KEY_PATTERN.matcher(key).matches()) {
            throw new ValidationException("context_key must match ^[a-zA-Z0-9][a-zA-Z0-9:_-]*$");
        }
        return key;
    }

    // LC-4: message/entity_ids caps are checked before any persist/fetch/ACP work (400 up front).
    // Passing validation implies context != null and message non-blank — callers use fields directly.
    public static void validateTurnInput(ChatContext context) {
        String message = context == null ? null : context.message();
        if (message == null || message.isBlank()) {
            throw new ValidationException("message is required");
        }
        if (message.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new ValidationException("message must be at most " + (MAX_MESSAGE_BYTES / 1024) + "KB");
        }
        if (context.entityIds() != null && context.entityIds().size() > MAX_ENTITY_IDS) {
            throw new ValidationException("entity_ids must contain at most " + MAX_ENTITY_IDS + " items");
        }
        if (context.model() != null && context.model().length() > MAX_MODEL_ID_LENGTH) {
            throw new ValidationException("model must be at most " + MAX_MODEL_ID_LENGTH + " characters");
        }
    }

    // LC-3: first page = newest N (returned oldest-first so the client renders as before); the cursor
    // of the oldest row in the page leads the next page further into the past.
    @Transactional(readOnly = true)
    public MessagePage getMessages(UUID conversationId, UUID ownerUserId, Integer limit, Cursor before) {
        requireOwnedConversation(conversationId, ownerUserId);
        int pageSize = limit == null ? DEFAULT_MESSAGE_LIMIT : limit;
        int fetchSize = pageSize + 1;
        List<AssistantChatMessageEntity> rows = before == null
                ? chatMessageRepository.findFirstPageByConversationId(conversationId, fetchSize)
                : chatMessageRepository.findPageByConversationIdBefore(conversationId, before.at(), before.id(), fetchSize);
        return messagePageOf(rows, pageSize);
    }

    // LC-1 soft-delete: the row and its messages stay for audit; every read (list, messages, rename,
    // idempotency entry) treats the conversation as gone.
    @Transactional
    public void deleteConversation(UUID conversationId, UUID ownerUserId) {
        requireOwnedConversation(conversationId, ownerUserId);
        // #6: drop the gate link too — a link to a soft-deleted conversation must not resurrect the chat;
        // the next gate-ask recreates a fresh one (resolveOrCreateConversation self-heal).
        conversationRepository.deleteById(conversationId);
        conversationRepository.deleteGateLinksByConversationId(conversationId);
    }

    // LC-2: chats die with their auth session (logout/expiry) and after the retention window (0 = forever).
    @Scheduled(cron = "0 11 * * * *")
    @Transactional
    public void sweepExpiredConversations() {
        Instant now = Instant.now();
        Instant cutoff = chatProperties.getRetentionDays() > 0
                ? now.minus(Duration.ofDays(chatProperties.getRetentionDays())) : null;
        int bySession;
        int byRetention;
        if (ownedCleanup != null) {
            var removed = ownedCleanup.expire(now, cutoff);
            bySession = removed.bySession();
            byRetention = removed.byRetention();
        } else {
            bySession = conversationRepository.softDeleteByDeadAuthSession(now);
            byRetention = cutoff == null ? 0 : conversationRepository.softDeleteInactiveAssistantBefore(cutoff, now);
        }
        if (bySession > 0 || byRetention > 0) {
            log.info("assistant_chat_sweep bySession={} byRetention={}", bySession, byRetention);
        }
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
        var userMessage = userMessage(conversationId, message, idempotencyKey);
        try {
            chatMessageRepository.saveAndFlush(userMessage);
        } catch (ConflictException ex) {
            if (userMessage.getIdempotencyKey() == null) {
                throw ex;
            }
            return resolveKeyedTurn(conversationId, userMessage.getIdempotencyKey());
        }
        touchConversationUpdatedAt(conversationId);
        return Optional.empty();
    }

    /** Serialize acceptance with soft deletion and other turns on the committed binding. */
    @Transactional
    public Optional<String> persistOwnedUserMessage(UUID conversationId, UUID actor, String message, String idempotencyKey) {
        conversationOwners.lock(conversationId, actor).filter(owner -> owner.workerId() != null)
                .orElseThrow(() -> new NotFoundException("Assigned conversation not found: " + conversationId));
        var userMessage = userMessage(conversationId, message, idempotencyKey);
        String key = userMessage.getIdempotencyKey();
        if (key != null && chatMessageRepository.findKeyedUserTurnId(conversationId, key).isPresent()) {
            return resolveKeyedTurn(conversationId, key);
        }
        chatMessageRepository.save(userMessage);
        touchConversationUpdatedAt(conversationId);
        return Optional.empty();
    }

    private AssistantChatMessageEntity userMessage(UUID conversationId, String message, String idempotencyKey) {
        return AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role("user")
                .content(SecretRedactor.redact(message))
                .idempotencyKey(TextUtil.trimToNull(idempotencyKey))
                .turnId(UUID.randomUUID().toString())
                .createdAt(Instant.now())
                .build();
    }

    private Optional<String> resolveKeyedTurn(UUID conversationId, String key) {
        var success = chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(conversationId, key);
        if (success.isPresent()) {
            return success;
        }
        if (chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(conversationId, key)) {
            return Optional.empty();
        }
        var started = chatMessageRepository.findKeyedUserCreatedAt(conversationId, key);
        if (started.isPresent() && started.get().isBefore(Instant.now().minus(ABANDONED_TURN_THRESHOLD))) {
            return Optional.empty();
        }
        throw new ConflictException("A turn is already in progress for this conversation");
    }

    /** Persist the agent's reply (or a safe error note) AFTER the turn; returns the persisted text. */
    @Transactional
    public String saveAgentReply(UUID conversationId, String agentContent, String idempotencyKey) {
        return saveAgentReply(conversationId, agentContent, false, idempotencyKey);
    }

    // errorFlag=true marks a turn-failed error note: replay excludes it so a retry re-runs the agent.
    // The reply is stamped with the SAME turnId as the keyed USER message (resolved by idempotencyKey) so replay
    // binds to the exact turn and a later successful turn can never masquerade as this turn's reply.
    @Transactional
    public String saveAgentReply(UUID conversationId, String agentContent, boolean errorFlag, String idempotencyKey) {
        String turnId = resolveTurnId(conversationId, idempotencyKey);
        String content = SecretRedactor.redact(agentContent == null ? "" : agentContent);
        if (!errorFlag) {
            // FEAT-1: lift assistant-proposal blocks out of the persisted text into PENDING rows + SSE.
            content = stripAndCreateProposals(conversationId, content);
        }
        chatMessageRepository.save(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role("agent")
                .content(content)
                .idempotencyKey(null)
                .errorFlag(errorFlag)
                .turnId(turnId)
                .createdAt(Instant.now())
                .build());
        touchConversationUpdatedAt(conversationId);
        return content;
    }

    private String stripAndCreateProposals(UUID conversationId, String content) {
        UUID ownerUserId = conversationRepository.findById(conversationId)
                .map(AssistantConversationEntity::getOwnerUserId)
                .orElse(null);
        if (ownerUserId == null) {
            return content;
        }
        return assistantProposalService.extractAndCreate(conversationId, ownerUserId, content);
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
        if (conversationOwners != null) {
            return built.prompt() + "\n\nReply in ordinary chat Markdown. Include requested YAML directly in a fenced "
                    + "yaml block. Do not emit assistant-proposal blocks in this conversation.";
        }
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

    // LC-3: rows arrive newest-first; trim to the page, emit oldest-first, cursor at the oldest row.
    private MessagePage messagePageOf(List<AssistantChatMessageEntity> rowsNewestFirst, int pageSize) {
        boolean hasMore = rowsNewestFirst.size() > pageSize;
        List<AssistantChatMessageEntity> page = hasMore ? rowsNewestFirst.subList(0, pageSize) : rowsNewestFirst;
        Cursor next = (hasMore && !page.isEmpty())
                ? new Cursor(page.get(page.size() - 1).getCreatedAt(), page.get(page.size() - 1).getId())
                : null;
        return new MessagePage(reverse(page), next);
    }

    /** Conversation list item returned by {@link #listConversations}. */
    public record ConversationSummary(UUID id, String title, Instant updatedAt) {}

    /** Opaque pagination cursor: a (timestamp, id) compound key. */
    public record Cursor(Instant at, UUID id) {}

    public record ConversationPage(List<AssistantConversationEntity> rows, Cursor nextCursor) {}

    public record MessagePage(List<AssistantChatMessageEntity> rows, Cursor nextCursor) {}
}
