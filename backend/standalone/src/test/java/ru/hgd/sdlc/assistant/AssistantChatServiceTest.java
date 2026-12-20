package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnInput;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;
import ru.hgd.sdlc.domain.auth.AuthSession;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers warmth-gated history re-feed, the first-message title side effect, the
 * idempotency replay/reservation flow and cursor pagination.
 */
class AssistantChatServiceTest {

    private AssistantConversationRepository conversationRepository;
    private AssistantChatMessageRepository chatMessageRepository;
    private AssistantPromptBuilder promptBuilder;
    private AuthSessionRepository authSessionRepository;
    private int retentionDays;
    private AssistantProposalService assistantProposalService;
    private AssistantChatService service;
    private AssistantConversationOwnerStore owners;
    private AssistantConversationCleanup cleanup;
    private final UUID turnActor = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        conversationRepository = mock(AssistantConversationRepository.class);
        chatMessageRepository = mock(AssistantChatMessageRepository.class);
        promptBuilder = mock(AssistantPromptBuilder.class);
        authSessionRepository = mock(AuthSessionRepository.class);
        retentionDays = 30;
        assistantProposalService = mock(AssistantProposalService.class);
        // Pass through the rendered text for persistence-focused tests.
        when(assistantProposalService.renderBlocks(any()))
                .thenAnswer(inv -> inv.getArgument(0));
        owners = mock(AssistantConversationOwnerStore.class);
        when(owners.lock(any(), eq(turnActor)))
                .thenReturn(Optional.of(new AssistantConversationOwnerStore.Binding("assistant-worker", null)));
        cleanup = mock(AssistantConversationCleanup.class);
        when(cleanup.expire(any(), any())).thenReturn(new AssistantConversationCleanup.Expired(0, 0));
        service = new AssistantChatService(
                conversationRepository, chatMessageRepository, promptBuilder, authSessionRepository, () -> retentionDays,
                assistantProposalService, owners, cleanup);
    }

    @Test
    void historyReFedWhenSessionCold() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        User user = User.builder().id(owner).build();
        AssistantConversationEntity conv = conversation(convId, owner);
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(chatMessageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(convId))
                .thenReturn(List.of(msg("agent", "second"), msg("user", "first")));
        when(promptBuilder.buildWithCounts(any(), any(), any(), any()))
                .thenReturn(new AssistantPromptBuilder.BuildResult("composed", 0, 0));

        String prompt = service.buildPromptWithHistory(convId, user, context("hello?"), true, null);
        assertEquals("composed\n\nReply in ordinary chat Markdown. Include requested YAML directly in a fenced "
                + "yaml block. Do not emit assistant-proposal blocks in this conversation.", prompt);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AssistantChatMessageEntity>> cap = ArgumentCaptor.forClass(List.class);
        verify(promptBuilder, times(1)).buildWithCounts(cap.capture(), any(), any(), any());
        List<AssistantChatMessageEntity> fed = cap.getValue();
        assertEquals(2, fed.size(), "cold session must re-feed full history: " + fed);
        assertEquals("first", fed.get(0).getContent());
        assertEquals("second", fed.get(1).getContent());
    }

    @Test
    void historySkippedWhenSessionWarm() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        User user = User.builder().id(owner).build();
        AssistantConversationEntity conv = conversation(convId, owner);
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(chatMessageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(convId))
                .thenReturn(List.of(msg("agent", "second"), msg("user", "first")));
        when(promptBuilder.buildWithCounts(any(), any(), any(), any()))
                .thenReturn(new AssistantPromptBuilder.BuildResult("composed", 0, 0));

        service.buildPromptWithHistory(convId, user, context("hello?"), false, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AssistantChatMessageEntity>> cap = ArgumentCaptor.forClass(List.class);
        verify(promptBuilder, times(1)).buildWithCounts(cap.capture(), any(), any(), any());
        assertTrue(cap.getValue().isEmpty(),
                "warm session must NOT re-feed history: " + cap.getValue());
    }

    @Test
    void firstMessageTitleSetRegardlessOfWarm() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        User user = User.builder().id(owner).build();
        AssistantConversationEntity conv = conversation(convId, owner);
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(chatMessageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(convId))
                .thenReturn(List.of());
        when(promptBuilder.buildWithCounts(any(), any(), any(), any()))
                .thenReturn(new AssistantPromptBuilder.BuildResult("composed", 0, 0));

        service.buildPromptWithHistory(convId, user, context("what is the run status?"), false, null);

        verify(conversationRepository, times(1)).save(conv);
        assertTrue(conv.getTitle().startsWith("what is the run status"),
                "title derived from first message: " + conv.getTitle());
    }

    @Test
    void requireOwnedConversationThrowsForNonOwner() {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findById(convId))
                .thenReturn(Optional.of(conversation(convId, owner)));

        assertThrows(NotFoundException.class,
                () -> service.requireOwnedConversation(convId, stranger));
    }

    @Test
    void findIdempotentReplyReturnsCachedAgentReply() {
        UUID convId = UUID.randomUUID();
        String key = "client-key-1";
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, key))
                .thenReturn(Optional.of("cached agent reply"));

        Optional<String> reply = service.findIdempotentReply(convId, key);

        assertTrue(reply.isPresent());
        assertEquals("cached agent reply", reply.get());
    }

    @Test
    void findIdempotentReplyEmptyWhenKeyAbsent() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(eq(convId), any()))
                .thenReturn(Optional.empty());

        assertTrue(service.findIdempotentReply(convId, "missing").isEmpty());
        // null/blank key short-circuits without hitting the repo.
        assertTrue(service.findIdempotentReply(convId, null).isEmpty());
        verify(chatMessageRepository, never())
                .findAgentReplyByConversationIdAndIdempotencyKey(convId, null);
    }

    @Test
    void persistOwnedUserMessageStoresUserWithKeyForFreshTurn() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, UUID.randomUUID())));

        Optional<String> result = service.persistOwnedUserMessage(convId, turnActor, "hi", "key-1");

        assertTrue(result.isEmpty(), "fresh turn must persist the user message and return empty");
        ArgumentCaptor<AssistantChatMessageEntity> cap = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        verify(chatMessageRepository, times(1)).save(cap.capture());
        AssistantChatMessageEntity saved = cap.getValue();
        assertEquals("user", saved.getRole());
        assertEquals("hi", saved.getContent());
        assertEquals("key-1", saved.getIdempotencyKey());
    }

    @Test
    void persistOwnedUserMessageReturnsCachedSuccessReplyForReservedKey() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.findKeyedUserTurnId(convId, "dup"))
                .thenReturn(Optional.of("reserved-turn"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.of("prior agent reply"));

        Optional<String> result = service.persistOwnedUserMessage(convId, turnActor, "hi", "dup");

        assertTrue(result.isPresent());
        assertEquals("prior agent reply", result.get(),
                "concurrent replay of the same key must return the already-saved success reply");
    }

    @Test
    void persistOwnedUserMessageReRunsWhenPriorTurnErrored() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.findKeyedUserTurnId(convId, "dup"))
                .thenReturn(Optional.of("reserved-turn"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.empty());
        when(chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(convId, "dup"))
                .thenReturn(true);

        Optional<String> result = service.persistOwnedUserMessage(convId, turnActor, "hi", "dup");

        assertTrue(result.isEmpty(),
                "an errored prior turn must allow an idempotent re-run (no cached error)");
        verify(chatMessageRepository, never()).findKeyedUserCreatedAt(convId, "dup");
    }

    @Test
    void persistOwnedUserMessageReRunsWhenPriorTurnAbandoned() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.findKeyedUserTurnId(convId, "dup"))
                .thenReturn(Optional.of("reserved-turn"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.empty());
        when(chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(convId, "dup"))
                .thenReturn(false);
        when(chatMessageRepository.findKeyedUserCreatedAt(convId, "dup"))
                .thenReturn(Optional.of(Instant.now().minus(java.time.Duration.ofMinutes(10))));

        Optional<String> result = service.persistOwnedUserMessage(convId, turnActor, "hi", "dup");

        assertTrue(result.isEmpty(),
                "a stale orphan user row (abandoned turn) must allow an idempotent re-run");
    }

    @Test
    void persistOwnedUserMessageConflictsWhenTurnInFlight() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.findKeyedUserTurnId(convId, "dup"))
                .thenReturn(Optional.of("reserved-turn"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.empty());
        when(chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(convId, "dup"))
                .thenReturn(false);
        when(chatMessageRepository.findKeyedUserCreatedAt(convId, "dup"))
                .thenReturn(Optional.of(Instant.now()));

        assertThrows(ConflictException.class,
                () -> service.persistOwnedUserMessage(convId, turnActor, "hi", "dup"),
                "a recent user row with no reply is an in-flight turn -> 409");
    }

    @Test
    void persistOwnedUserMessageRejectsUnboundDeletedOrForeignConversation() {
        UUID convId = UUID.randomUUID();
        when(owners.lock(convId, turnActor)).thenReturn(Optional.of(new AssistantConversationOwnerStore.Binding(null, null)))
                .thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.persistOwnedUserMessage(convId, turnActor, "hi", "k"));
        assertThrows(NotFoundException.class, () -> service.persistOwnedUserMessage(convId, turnActor, "hi", "k"));
        verify(chatMessageRepository, never()).save(any());
    }

    @Test
    void saveAgentReplyErrorFlagPropagated() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageRepository.findKeyedUserTurnId(convId, "key-x"))
                .thenReturn(Optional.of("turn-x"));

        service.saveAgentReply(convId, "Assistant failed to respond.", true, "key-x");

        ArgumentCaptor<AssistantChatMessageEntity> cap = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        verify(chatMessageRepository, times(1)).save(cap.capture());
        assertEquals(Boolean.TRUE, cap.getValue().getErrorFlag(),
                "an error note must be flagged so idempotency excludes it");
        assertEquals("turn-x", cap.getValue().getTurnId(),
                "the reply must carry the keyed USER message's turnId so replay binds to the exact turn");
    }

    @Test
    void conversationsPaginationReportsNextCursorWhenMore() {
        UUID owner = UUID.randomUUID();
        AssistantConversationEntity a = conversation(UUID.randomUUID(), owner);
        AssistantConversationEntity b = conversation(UUID.randomUUID(), owner);
        // service fetches limit+1; returning 3 with limit 2 -> hasMore, last = b.
        when(conversationRepository.findFirstPageByOwnerUserId(eq(owner), eq(ConversationKind.ASSISTANT), isNull(), anyInt()))
                .thenReturn(List.of(a, a, b));

        AssistantChatService.ConversationPage page =
                service.listConversations(owner, 2, null, null);

        assertEquals(2, page.rows().size());
        assertTrue(page.nextCursor() != null, "a full page must report a next cursor");
    }

    @Test
    void createConversationRejectedAtCap() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn((long) AssistantChatService.MAX_CONVERSATIONS_PER_USER);

        assertThrows(ConflictException.class, () -> service.createConversation(owner, null, null),
                "an owner already at the cap must be rejected with 409 (#11)");

        verify(conversationRepository, never()).save(any());
    }

    @Test
    void createConversationSavesUnderCap() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn((long) AssistantChatService.MAX_CONVERSATIONS_PER_USER - 1);
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity created = service.createConversation(owner, null, null);

        assertEquals(owner, created.getOwnerUserId());
        assertEquals(ConversationKind.ASSISTANT, created.getConversationKind(),
                "a new global conversation must be ASSISTANT-kind");
        verify(conversationRepository, times(1)).save(any());
    }

    @Test
    void requireAssistantKindRejectsGateConversation() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        AssistantConversationEntity gate = AssistantConversationEntity.builder()
                .id(convId).ownerUserId(owner).title("Gate chat")
                .conversationKind(ConversationKind.GATE)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(gate));

        assertThrows(ConflictException.class,
                () -> service.requireAssistantKind(convId, owner),
                "posting into a GATE conversation from the assistant surface must be rejected");
    }

    @Test
    void renameConversationTrimsAndAppliesTitle() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        AssistantConversationEntity conv = conversation(convId, owner);
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity renamed = service.renameConversation(convId, owner, "  new title  ");

        assertEquals("new title", renamed.getTitle());
        verify(conversationRepository, times(1)).save(conv);
    }

    @Test
    void renameConversationRejectsBlankTitle() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, owner)));

        assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.renameConversation(convId, owner, "   "),
                "a blank title must be rejected as validation");
    }

    @Test
    void deleteConversationSoftDeletesWithoutPurgingMessages() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, owner)));

        service.deleteConversation(convId, owner);

        verify(conversationRepository).deleteGateLinksByConversationId(convId);
        verify(conversationRepository).deleteById(convId);
    }

    @Test
    void createConversationStampsAuthSessionFromToken() {
        UUID owner = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn(0L);
        when(authSessionRepository.findByToken("tok-1"))
                .thenReturn(Optional.of(AuthSession.builder().id(sessionId).build()));
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity created = service.createConversation(owner, "tok-1", null);

        assertEquals(sessionId, created.getAuthSessionId(),
                "LC-2: the chat must be bound to the caller's auth session");
    }

    @Test
    void createConversationWithoutTokenLeavesAuthSessionNull() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn(0L);
        when(authSessionRepository.findByToken(null)).thenReturn(Optional.empty());
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity created = service.createConversation(owner, null, null);

        assertTrue(created.getAuthSessionId() == null,
                "an unbound chat is only ever retired by retention, never by the session sweep");
    }

    @Test
    void createConversationPersistsContextKey() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn(0L);
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity created = service.createConversation(owner, null, "run:11111111-1111-1111-1111-111111111111");

        assertEquals("run:11111111-1111-1111-1111-111111111111", created.getContextKey(),
                "the page context the chat was opened on must be persisted");
    }

    @Test
    void createConversationBlankContextKeyStoredAsNull() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn(0L);
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity created = service.createConversation(owner, null, "   ");

        assertTrue(created.getContextKey() == null, "a blank key reads as absent (general chat)");
    }

    @Test
    void createConversationAcceptsMaxLengthKey() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(owner, ConversationKind.ASSISTANT))
                .thenReturn(0L);
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        String key = "a" + "b".repeat(AssistantChatService.MAX_CONTEXT_KEY_LENGTH - 1);

        AssistantConversationEntity created = service.createConversation(owner, null, key);

        assertEquals(key, created.getContextKey(), "exactly 120 chars is the accepted boundary");
    }

    @Test
    void createConversationRejectsInvalidContextKey() {
        UUID owner = UUID.randomUUID();

        for (String bad : new String[] {
                "-run:1", "_run:1", ":run:1",
                "run key", "run:key!", "рун:1", "run:\n1",
                "a" .repeat(AssistantChatService.MAX_CONTEXT_KEY_LENGTH + 1)}) {
            assertThrows(ValidationException.class, () -> service.createConversation(owner, null, bad),
                    "key must be rejected: [" + bad + "]");
        }

        verify(conversationRepository, never()).save(any());
    }

    @Test
    void messagesFirstPageIsNewestAscendingWithPastCursor() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, owner)));
        Instant t1 = Instant.now().minusSeconds(60);
        Instant t2 = Instant.now().minusSeconds(30);
        Instant t3 = Instant.now();
        AssistantChatMessageEntity m1 = msgAt("user", "first", t1);
        AssistantChatMessageEntity m2 = msgAt("agent", "second", t2);
        AssistantChatMessageEntity m3 = msgAt("user", "third", t3);
        // service fetches limit+1; repo returns newest-first.
        when(chatMessageRepository.findFirstPageByConversationId(convId, 3))
                .thenReturn(List.of(m3, m2, m1));

        AssistantChatService.MessagePage page = service.getMessages(convId, owner, 2, null);

        assertEquals(List.of(m2.getId(), m3.getId()),
                page.rows().stream().map(AssistantChatMessageEntity::getId).toList(),
                "LC-3: first page = the NEWEST 2, emitted oldest-first");
        assertNotNull(page.nextCursor(), "a full page must report a next cursor");
        assertEquals(m2.getId(), page.nextCursor().id(),
                "the cursor sits on the page's oldest row and leads into the past");
        assertEquals(t2, page.nextCursor().at());
    }

    @Test
    void messagesCursorPageGoesOlder() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, owner)));
        Instant t1 = Instant.now().minusSeconds(60);
        Instant t2 = Instant.now().minusSeconds(30);
        AssistantChatMessageEntity m1 = msgAt("user", "first", t1);
        AssistantChatMessageEntity m2 = msgAt("agent", "second", t2);
        when(chatMessageRepository.findPageByConversationIdBefore(eq(convId), eq(t2), eq(m2.getId()), anyInt()))
                .thenReturn(List.of(m1));

        AssistantChatService.MessagePage page = service.getMessages(convId, owner, 2, new AssistantChatService.Cursor(t2, m2.getId()));

        assertEquals(List.of(m1.getId()),
                page.rows().stream().map(AssistantChatMessageEntity::getId).toList(),
                "LC-3: the cursor page returns strictly older messages, oldest-first");
        assertTrue(page.nextCursor() == null, "no more history -> no cursor");
    }

    @Test
    void validateTurnInputRejectsOversizedMessage() {
        String big = "x".repeat(AssistantTurnInput.MAX_MESSAGE_BYTES + 1);

        ValidationException ex = assertThrows(ValidationException.class,
                () -> AssistantTurnInput.validateTurnInput(new ChatContext(big, null, List.of())));

        assertTrue(ex.getMessage().contains("32KB"), "the cap must be named in the error: " + ex.getMessage());
    }

    @Test
    void validateTurnInputRejectsTooManyEntityIds() {
        List<ChatContext.EntityId> ids = Collections.nCopies(AssistantTurnInput.MAX_ENTITY_IDS + 1,
                (ChatContext.EntityId) null);

        assertThrows(ValidationException.class,
                () -> AssistantTurnInput.validateTurnInput(new ChatContext("hello", null, ids)),
                "LC-4: entity_ids above the cap must be rejected before persist/ACP");
    }

    @Test
    void validateTurnInputAcceptsBoundarySizes() {
        String exact = "x".repeat(AssistantTurnInput.MAX_MESSAGE_BYTES);
        List<ChatContext.EntityId> ids = Collections.nCopies(AssistantTurnInput.MAX_ENTITY_IDS,
                (ChatContext.EntityId) null);

        AssistantTurnInput.validateTurnInput(new ChatContext(exact, null, ids));
    }

    @Test
    void validateTurnInputRejectsBlankMessage() {
        assertThrows(ValidationException.class,
                () -> AssistantTurnInput.validateTurnInput(new ChatContext("   ", null, List.of())));
        assertThrows(ValidationException.class, () -> AssistantTurnInput.validateTurnInput(null));
    }

    @Test
    void persistOwnedUserMessageRedactsSecretsBeforeSave() {
        UUID convId = UUID.randomUUID();
        String secret = "my key is sk-abcdefghijklmnopqrstuv okay";

        service.persistOwnedUserMessage(convId, turnActor, secret, null);

        ArgumentCaptor<AssistantChatMessageEntity> cap = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        verify(chatMessageRepository, times(1)).save(cap.capture());
        assertTrue(cap.getValue().getContent().contains("[REDACTED:"),
                "SEC-5: user messages must be redacted before they hit the DB");
        assertTrue(!cap.getValue().getContent().contains("sk-abcdefghijklmnopqrstuv"),
                "the secret itself must not survive");
    }

    @Test
    void saveAgentReplyRedactsSecretsBeforeSave() {
        UUID convId = UUID.randomUUID();
        String secret = "token: Bearer abcdefghijklmnopqrstuvwxyz";

        service.saveAgentReply(convId, secret, null);

        ArgumentCaptor<AssistantChatMessageEntity> cap = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        verify(chatMessageRepository, times(1)).save(cap.capture());
        assertTrue(cap.getValue().getContent().contains("[REDACTED:"),
                "SEC-5: agent replies must be redacted before they hit the DB");
    }

    @Test
    void saveAgentReplyStripsProposalsOnSuccessOnlyAndResolvesOwner() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, owner)));
        when(chatMessageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.saveAgentReply(convId, "stripped text", false, null);
        verify(assistantProposalService, times(1)).renderBlocks("stripped text");

        service.saveAgentReply(convId, "error note", true, null);
        verify(assistantProposalService, times(1)).renderBlocks(any());
    }

    @Test
    void sweepRetentionDisabledAtZeroDays() {
        retentionDays = 0;

        service.sweepExpiredConversations();

        // A null cutoff disables retention while current cleanup still checks expired sessions.
        verify(cleanup).expire(any(Instant.class), isNull());
    }

    private static AssistantConversationEntity conversation(UUID convId, UUID owner) {
        return AssistantConversationEntity.builder()
                .id(convId).ownerUserId(owner).title("New chat")
                .conversationKind(ConversationKind.ASSISTANT)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    private static AssistantChatMessageEntity msg(String role, String content) {
        return AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .role(role).content(content).createdAt(Instant.now()).build();
    }

    private static AssistantChatMessageEntity msgAt(String role, String content, Instant createdAt) {
        return AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .role(role).content(content).createdAt(createdAt).build();
    }

    private static ChatContext context(String message) {
        return new ChatContext(
                message,
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/run-console", "view", null),
                List.of());
    }
}

// Shared H2 seeding for the @SpringBootTest classes below: FK-safe wipe order, then a fresh owner row.
abstract class AssistantChatIntegrationTestBase {

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    protected UUID ownerUserId;

    @Autowired
    private AssistantConversationAccess ownership;

    protected UUID bindForTurn(UUID conversationId) {
        var owner = User.builder().id(ownerUserId).enabled(true).build();
        ownership.bind(conversationId, owner, new ChatContext("question", null, List.of()));
        return conversationId;
    }

    protected void setUpAssistantTables(String usernamePrefix) {
        jdbcTemplate.execute("DELETE FROM workspace_cleanup_jobs");
        jdbcTemplate.execute("DELETE FROM gate_conversation_link");
        jdbcTemplate.execute("DELETE FROM assistant_chat_messages");
        jdbcTemplate.execute("DELETE FROM assistant_proposals");
        jdbcTemplate.execute("DELETE FROM assistant_conversations");
        ownerUserId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, username, display_name, role, password_hash, enabled, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                ownerUserId,
                usernamePrefix + ownerUserId,
                usernamePrefix + ownerUserId,
                "FLOW_CONFIGURATOR",
                "noreply",
                true,
                Timestamp.from(Instant.now())
        );
    }
}

// Real-proxy regression for #4: the unit tests above build the service via new() (no @Transactional
// proxy), so they cannot reproduce the shared-tx rollback-only poisoning that surfaces as
// UnexpectedRollbackException at the outer commit on a legit idempotent-key replay.
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class AssistantChatServiceIdempotentReplayTest extends AssistantChatIntegrationTestBase {

    @Autowired
    private AssistantChatService assistantChatService;

    @BeforeEach
    void setUp() {
        setUpAssistantTables("replay-owner-");
    }

    @Test
    void idempotentReplayReturnsCachedReplyWithoutUnexpectedRollback() {
        UUID conversationId = bindForTurn(assistantChatService.createConversation(ownerUserId, null, null).getId());

        // Turn 1: persist under the committed binding, then save the matching agent reply.
        assertTrue(assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "hi", "replay-key").isEmpty());
        assistantChatService.saveAgentReply(conversationId, "cached agent reply", "replay-key");

        // Turn 2: the owner row lock protects the lookup of the existing keyed turn.
        Optional<String> reply = assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "hi again", "replay-key");

        assertTrue(reply.isPresent(), "idempotent replay must return the cached success reply");
        assertEquals("cached agent reply", reply.get());
    }

    @Test
    void turnBoundReplayDoesNotReturnLaterSuccessfulTurnsAnswer() {
        UUID conversationId = bindForTurn(assistantChatService.createConversation(ownerUserId, null, null).getId());

        // Turn K: keyed user message, then an ERROR-flagged agent reply (the agent failed this turn).
        assertTrue(assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "question K", "key-K").isEmpty());
        assistantChatService.saveAgentReply(conversationId, "K failed", true, "key-K");

        // Turn L: a DIFFERENT key/question whose agent reply SUCCEEDS — strictly later in time.
        assertTrue(assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "question L", "key-L").isEmpty());
        assistantChatService.saveAgentReply(conversationId, "L answer", false, "key-L");

        // Retry with key K: the prior turn errored, so persistOwnedUserMessage must signal re-run (empty) —
        // it must NOT return L's success answer.
        Optional<String> retryK =
                assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "question K retry", "key-K");
        assertTrue(retryK.isEmpty(),
                "retry of a failed turn must re-run (empty), not surface a later successful turn's answer");

        // The replay read itself is turn-bound: key K must NOT resolve to L's answer.
        Optional<String> replyK = assistantChatService.findIdempotentReply(conversationId, "key-K");
        assertTrue(replyK.isEmpty(),
                "turn-bound replay must NOT return turn L's answer for idempotency key K");

        // Sanity: key L still resolves to its own answer.
        assertEquals("L answer",
                assistantChatService.findIdempotentReply(conversationId, "key-L").orElseThrow(),
                "key L must still replay to its own cached success reply");
    }
}

// LC-1: deletion is a soft mark — rows and messages stay for audit while every read hides them.
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class AssistantConversationSoftDeleteTest extends AssistantChatIntegrationTestBase {

    @Autowired
    private AssistantChatService assistantChatService;

    @Autowired
    private AssistantConversationRepository conversationRepository;

    @BeforeEach
    void setUp() {
        setUpAssistantTables("soft-delete-owner-");
    }

    @Test
    void deletedConversationHiddenFromReadsButRowsAndMessagesKept() {
        UUID conversationId = bindForTurn(assistantChatService.createConversation(ownerUserId, null, null).getId());
        assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "what did the user write", "sd-key");
        assistantChatService.saveAgentReply(conversationId, "an answer", "sd-key");

        assistantChatService.deleteConversation(conversationId, ownerUserId);

        Integer marked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations WHERE id = ? AND deleted_at IS NOT NULL",
                Integer.class, conversationId);
        assertEquals(1, marked, "the conversation row must stay, marked deleted_at");
        Integer keptMessages = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_chat_messages WHERE conversation_id = ?",
                Integer.class, conversationId);
        assertEquals(2, keptMessages, "messages must stay for audit");

        assertTrue(assistantChatService.listConversations(ownerUserId, null, null, null).rows().isEmpty(),
                "deleted conversations are hidden from the list");
        assertThrows(NotFoundException.class,
                () -> assistantChatService.getMessages(conversationId, ownerUserId, null, null));
        assertThrows(NotFoundException.class,
                () -> assistantChatService.renameConversation(conversationId, ownerUserId, "after delete"));
        assertThrows(NotFoundException.class,
                () -> assistantChatService.requireAssistantKind(conversationId, ownerUserId),
                "the chat/idempotency entry point must 404 for a deleted conversation");
        assertTrue(conversationRepository.findById(conversationId).isEmpty(),
                "port reads treat soft-deleted as absent");
    }

    @Test
    void deletedConversationFreesThePerUserCapSlot() {
        for (int i = 0; i < AssistantChatService.MAX_CONVERSATIONS_PER_USER; i++) {
            assistantChatService.createConversation(ownerUserId, null, null);
        }
        UUID toDelete = assistantChatService.listConversations(ownerUserId, null, null, null).rows().get(0).getId();
        assertThrows(ConflictException.class, () -> assistantChatService.createConversation(ownerUserId, null, null),
                "the cap must still hold at the limit");

        assistantChatService.deleteConversation(toDelete, ownerUserId);

        assertEquals(AssistantChatService.MAX_CONVERSATIONS_PER_USER - 1,
                assistantChatService.listConversations(ownerUserId, null, null, null).rows().size(),
                "soft-deleted conversations are not listed");
        assistantChatService.createConversation(ownerUserId, null, null);
    }
}

// LC-2: chats die with their auth session (logout/expiry) and after the retention window (0 = forever).
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class AssistantConversationLifecycleSweepTest extends AssistantChatIntegrationTestBase {

    @Autowired
    private AssistantChatService assistantChatService;

    @Autowired
    private SystemSettingStore settings;

    @Autowired
    private AuthCommandUseCase auth;

    private final List<UUID> insertedSessions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        setUpAssistantTables("sweep-owner-");
        settings.updateAssistantChatRetentionDays(30, "test");
    }

    @AfterEach
    void deleteInsertedSessions() {
        insertedSessions.forEach(id -> jdbcTemplate.update("DELETE FROM sessions WHERE id = ?", id));
    }

    private UUID insertSession(String token, Instant expiresAt) {
        UUID sessionId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO sessions (id, user_id, token_hash, expires_at, created_at) VALUES (?, ?, ?, ?, ?)",
                sessionId, ownerUserId, SessionTokenHasher.hash(token), Timestamp.from(expiresAt), Timestamp.from(Instant.now()));
        insertedSessions.add(sessionId);
        return sessionId;
    }

    private int deletedCount(UUID conversationId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations WHERE id = ? AND deleted_at IS NOT NULL",
                Integer.class, conversationId);
        return count == null ? 0 : count;
    }

    @Test
    void messagesPaginateNewestFirstIntoThePast() throws InterruptedException {
        UUID conversationId = bindForTurn(assistantChatService.createConversation(ownerUserId, null, null).getId());
        for (int i = 1; i <= 5; i++) {
            assistantChatService.persistOwnedUserMessage(conversationId, ownerUserId, "m" + i, "pag-key-" + i);
            Thread.sleep(5); // distinct createdAt so the (createdAt, id) cursor is deterministic
        }

        AssistantChatService.MessagePage first = assistantChatService.getMessages(conversationId, ownerUserId, 2, null);
        assertEquals(List.of("m4", "m5"),
                first.rows().stream().map(AssistantChatMessageEntity::getContent).toList(),
                "LC-3: first page = the newest 2, emitted oldest-first");
        assertTrue(first.nextCursor() != null, "more history -> cursor present");

        AssistantChatService.MessagePage older =
                assistantChatService.getMessages(conversationId, ownerUserId, 2, first.nextCursor());
        assertEquals(List.of("m2", "m3"),
                older.rows().stream().map(AssistantChatMessageEntity::getContent).toList(),
                "the cursor page returns strictly older messages");
        assertTrue(older.nextCursor() != null);

        AssistantChatService.MessagePage last =
                assistantChatService.getMessages(conversationId, ownerUserId, 2, older.nextCursor());
        assertEquals(List.of("m1"),
                last.rows().stream().map(AssistantChatMessageEntity::getContent).toList(),
                "the tail page has the oldest message");
        assertTrue(last.nextCursor() == null, "no more history -> no cursor");
    }

    @Test
    void conversationDiesWhenAuthSessionRevoked() {
        String token = "sweep-tok-" + UUID.randomUUID();
        UUID sessionId = insertSession(token, Instant.now().plusSeconds(3600));
        UUID conversationId = assistantChatService.createConversation(ownerUserId, token, null).getId();

        String boundSession = jdbcTemplate.queryForObject(
                "SELECT auth_session_id FROM assistant_conversations WHERE id = ?", String.class, conversationId);
        assertEquals(sessionId.toString(), boundSession, "LC-2: creation stamps the auth session id");

        assistantChatService.sweepExpiredConversations();
        assertEquals(0, deletedCount(conversationId), "a live session keeps the chat");

        auth.logout(new LogoutCommand(token));
        assistantChatService.sweepExpiredConversations();

        assertEquals(1, deletedCount(conversationId), "a revoked session soft-deletes its chats");
        assertTrue(assistantChatService.listConversations(ownerUserId, null, null, null).rows().isEmpty(),
                "swept chats disappear from the list");
    }

    @Test
    void conversationDiesWhenAuthSessionExpired() {
        String token = "sweep-tok-" + UUID.randomUUID();
        insertSession(token, Instant.now().minusSeconds(1)); // row still present, already expired
        UUID conversationId = assistantChatService.createConversation(ownerUserId, token, null).getId();

        assistantChatService.sweepExpiredConversations();

        assertEquals(1, deletedCount(conversationId), "an expired session row soft-deletes its chats too");
    }

    @Test
    void retentionSweepsOnlyStaleAssistantChats() {
        UUID staleAssistant = bindForTurn(assistantChatService.createConversation(ownerUserId, null, null).getId());
        UUID freshAssistant = assistantChatService.createConversation(ownerUserId, null, null).getId();
        UUID staleGate = UUID.randomUUID();
        Instant stale = Instant.now().minus(40, ChronoUnit.DAYS);
        jdbcTemplate.update(
                "INSERT INTO assistant_conversations (id, owner_user_id, title, conversation_kind, created_at, updated_at) "
                        + "VALUES (?, ?, 'Gate chat', 'GATE', ?, ?)",
                staleGate, ownerUserId, Timestamp.from(stale), Timestamp.from(stale));
        jdbcTemplate.update("UPDATE assistant_conversations SET updated_at = ? WHERE id = ?",
                Timestamp.from(stale), staleAssistant);

        assistantChatService.sweepExpiredConversations();

        assertEquals(1, deletedCount(staleAssistant), "an ASSISTANT chat inactive past retention is swept");
        assertEquals(0, deletedCount(freshAssistant), "a fresh chat survives");
        assertEquals(0, deletedCount(staleGate), "GATE chats are never swept by retention");
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM workspace_cleanup_jobs WHERE target_kind='ASSISTANT_CONVERSATION' AND target_key=?
                """, Integer.class, staleAssistant.toString()));
        assertEquals(0, assistantChatService.sweepExpiredConversations());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM workspace_cleanup_jobs", Integer.class));
    }

    @Test
    void retentionDisabledAtZeroDaysKeepsStaleChats() {
        UUID stale = assistantChatService.createConversation(ownerUserId, null, null).getId();
        jdbcTemplate.update("UPDATE assistant_conversations SET updated_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(400, ChronoUnit.DAYS)), stale);
        settings.updateAssistantChatRetentionDays(0, "test");

        assistantChatService.sweepExpiredConversations();

        assertEquals(0, deletedCount(stale), "retention-days=0 = keep forever");
        settings.updateAssistantChatRetentionDays(30, "test");
    }
}

// Page-context keyed ASSISTANT chats: both list variants are ASSISTANT-only and the key filter holds on every cursor page.
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class AssistantConversationContextKeyTest extends AssistantChatIntegrationTestBase {

    @Autowired
    private AssistantChatService assistantChatService;

    @BeforeEach
    void setUp() {
        setUpAssistantTables("context-key-owner-");
    }

    @Test
    void listNarrowsToTheRequestedContextKeyOnly() {
        UUID runChat = assistantChatService
                .createConversation(ownerUserId, null, "run:11111111-1111-1111-1111-111111111111").getId();
        assistantChatService.createConversation(ownerUserId, null, "run:22222222-2222-2222-2222-222222222222");
        assistantChatService.createConversation(ownerUserId, null, "screen:PROJECTS");
        assistantChatService.createConversation(ownerUserId, null, null);

        List<UUID> listed = assistantChatService
                .listConversations(ownerUserId, null, null, "run:11111111-1111-1111-1111-111111111111")
                .rows().stream().map(AssistantConversationEntity::getId).toList();

        assertEquals(List.of(runChat), listed, "only chats of the exact context key are listed");
    }

    @Test
    void listWithoutContextKeyHidesGateConversations() {
        UUID assistantChat = assistantChatService.createConversation(ownerUserId, null, "screen:PROJECTS").getId();
        jdbcTemplate.update(
                "INSERT INTO assistant_conversations (id, owner_user_id, title, conversation_kind, created_at, updated_at) "
                        + "VALUES (?, ?, 'Gate chat', 'GATE', ?, ?)",
                UUID.randomUUID(), ownerUserId, Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));

        List<AssistantConversationEntity> rows =
                assistantChatService.listConversations(ownerUserId, null, null, null).rows();

        assertEquals(1, rows.size(), "GATE chats are visible only as rows on their run page");
        assertEquals(assistantChat, rows.get(0).getId());
    }

    @Test
    void cursorPagesKeepTheContextKeyFilter() throws InterruptedException {
        String key = "flow-editor:33333333-3333-3333-3333-333333333333";
        UUID oldest = assistantChatService.createConversation(ownerUserId, null, key).getId();
        Thread.sleep(5); // distinct updatedAt so the (updatedAt, id) cursor is deterministic
        assistantChatService.createConversation(ownerUserId, null, "screen:RUN_CONSOLE");
        Thread.sleep(5);
        UUID middle = assistantChatService.createConversation(ownerUserId, null, key).getId();
        Thread.sleep(5);
        UUID newest = assistantChatService.createConversation(ownerUserId, null, key).getId();

        AssistantChatService.ConversationPage first =
                assistantChatService.listConversations(ownerUserId, 2, null, key);
        assertEquals(List.of(newest, middle),
                first.rows().stream().map(AssistantConversationEntity::getId).toList(),
                "the first page carries only the key's chats, newest-first");
        assertTrue(first.nextCursor() != null, "a full page must report a next cursor");

        AssistantChatService.ConversationPage second =
                assistantChatService.listConversations(ownerUserId, 2, first.nextCursor(), key);
        assertEquals(List.of(oldest),
                second.rows().stream().map(AssistantConversationEntity::getId).toList(),
                "the cursor page keeps the key filter and never leaks other contexts");
        assertTrue(second.nextCursor() == null, "the tail page has no cursor");
    }

    @Test
    void createPersistsContextKeyColumn() {
        UUID conversationId = assistantChatService
                .createConversation(ownerUserId, null, "gate:44444444-4444-4444-4444-444444444444").getId();

        String stored = jdbcTemplate.queryForObject(
                "SELECT context_key FROM assistant_conversations WHERE id = ?", String.class, conversationId);
        assertEquals("gate:44444444-4444-4444-4444-444444444444", stored, "the key must survive the round trip to the DB");
    }
}
