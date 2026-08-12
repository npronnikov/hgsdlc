package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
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
    private AssistantChatService service;

    @BeforeEach
    void setUp() {
        conversationRepository = mock(AssistantConversationRepository.class);
        chatMessageRepository = mock(AssistantChatMessageRepository.class);
        promptBuilder = mock(AssistantPromptBuilder.class);
        service = new AssistantChatService(conversationRepository, chatMessageRepository, promptBuilder);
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

        service.buildPromptWithHistory(convId, user, context("hello?"), true, null);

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
    void persistUserMessageStoresUserWithKeyForFreshTurn() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conversation(convId, UUID.randomUUID())));

        Optional<String> result = service.persistUserMessage(convId, "hi", "key-1");

        assertTrue(result.isEmpty(), "fresh turn must persist the user message and return empty");
        ArgumentCaptor<AssistantChatMessageEntity> cap = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        verify(chatMessageRepository, times(1)).saveAndFlush(cap.capture());
        AssistantChatMessageEntity saved = cap.getValue();
        assertEquals("user", saved.getRole());
        assertEquals("hi", saved.getContent());
        assertEquals("key-1", saved.getIdempotencyKey());
    }

    @Test
    void persistUserMessageReturnsCachedSuccessReplyOnConflict() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.saveAndFlush(any()))
                .thenThrow(new ConflictException("Idempotency key already reserved"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.of("prior agent reply"));

        Optional<String> result = service.persistUserMessage(convId, "hi", "dup");

        assertTrue(result.isPresent());
        assertEquals("prior agent reply", result.get(),
                "concurrent replay of the same key must return the already-saved success reply");
    }

    @Test
    void persistUserMessageReRunsWhenPriorTurnErrored() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.saveAndFlush(any()))
                .thenThrow(new ConflictException("Idempotency key already reserved"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.empty());
        when(chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(convId, "dup"))
                .thenReturn(true);

        Optional<String> result = service.persistUserMessage(convId, "hi", "dup");

        assertTrue(result.isEmpty(),
                "an errored prior turn must allow an idempotent re-run (no cached error)");
        verify(chatMessageRepository, never()).findKeyedUserCreatedAt(convId, "dup");
    }

    @Test
    void persistUserMessageReRunsWhenPriorTurnAbandoned() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.saveAndFlush(any()))
                .thenThrow(new ConflictException("Idempotency key already reserved"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.empty());
        when(chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(convId, "dup"))
                .thenReturn(false);
        when(chatMessageRepository.findKeyedUserCreatedAt(convId, "dup"))
                .thenReturn(Optional.of(Instant.now().minus(java.time.Duration.ofMinutes(10))));

        Optional<String> result = service.persistUserMessage(convId, "hi", "dup");

        assertTrue(result.isEmpty(),
                "a stale orphan user row (abandoned turn) must allow an idempotent re-run");
    }

    @Test
    void persistUserMessageConflictsWhenTurnInFlight() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.saveAndFlush(any()))
                .thenThrow(new ConflictException("Idempotency key already reserved"));
        when(chatMessageRepository.findAgentReplyByConversationIdAndIdempotencyKey(convId, "dup"))
                .thenReturn(Optional.empty());
        when(chatMessageRepository.hasErrorAgentReplyByIdempotencyKey(convId, "dup"))
                .thenReturn(false);
        when(chatMessageRepository.findKeyedUserCreatedAt(convId, "dup"))
                .thenReturn(Optional.of(Instant.now()));

        assertThrows(ConflictException.class,
                () -> service.persistUserMessage(convId, "hi", "dup"),
                "a recent user row with no reply is an in-flight turn -> 409");
    }

    @Test
    void saveAgentReplyErrorFlagPropagated() {
        UUID convId = UUID.randomUUID();
        when(chatMessageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.saveAgentReply(convId, "Assistant failed to respond.", true);

        ArgumentCaptor<AssistantChatMessageEntity> cap = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        verify(chatMessageRepository, times(1)).save(cap.capture());
        assertEquals(Boolean.TRUE, cap.getValue().getErrorFlag(),
                "an error note must be flagged so idempotency excludes it");
    }

    @Test
    void conversationsPaginationReportsNextCursorWhenMore() {
        UUID owner = UUID.randomUUID();
        AssistantConversationEntity a = conversation(UUID.randomUUID(), owner);
        AssistantConversationEntity b = conversation(UUID.randomUUID(), owner);
        // service fetches limit+1; returning 3 with limit 2 -> hasMore, last = b.
        when(conversationRepository.findFirstPageByOwnerUserId(eq(owner), anyInt()))
                .thenReturn(List.of(a, a, b));

        AssistantChatService.ConversationPage page =
                service.listConversations(owner, 2, null);

        assertEquals(2, page.rows().size());
        assertTrue(page.nextCursor() != null, "a full page must report a next cursor");
    }

    @Test
    void createConversationRejectedAtCap() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserId(owner))
                .thenReturn((long) AssistantChatService.MAX_CONVERSATIONS_PER_USER);

        assertThrows(ConflictException.class, () -> service.createConversation(owner),
                "an owner already at the cap must be rejected with 409 (#11)");

        verify(conversationRepository, never()).save(any());
    }

    @Test
    void createConversationSavesUnderCap() {
        UUID owner = UUID.randomUUID();
        when(conversationRepository.countByOwnerUserId(owner))
                .thenReturn((long) AssistantChatService.MAX_CONVERSATIONS_PER_USER - 1);
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssistantConversationEntity created = service.createConversation(owner);

        assertEquals(owner, created.getOwnerUserId());
        verify(conversationRepository, times(1)).save(any());
    }

    private static AssistantConversationEntity conversation(UUID convId, UUID owner) {
        return AssistantConversationEntity.builder()
                .id(convId).ownerUserId(owner).title("New chat")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    private static AssistantChatMessageEntity msg(String role, String content) {
        return AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .role(role).content(content).createdAt(Instant.now()).build();
    }

    private static ChatContext context(String message) {
        return new ChatContext(
                message,
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/run-console", "view", null),
                List.of());
    }
}

// Real-proxy regression for #4: the unit tests above build the service via new() (no @Transactional
// proxy), so they cannot reproduce the shared-tx rollback-only poisoning that surfaces as
// UnexpectedRollbackException at the outer commit on a legit idempotent-key replay.
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class AssistantChatServiceIdempotentReplayTest {

    @Autowired
    private AssistantChatService assistantChatService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID ownerUserId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM gate_conversation_link");
        jdbcTemplate.execute("DELETE FROM assistant_chat_messages");
        jdbcTemplate.execute("DELETE FROM assistant_conversations");
        ownerUserId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, username, display_name, role, password_hash, enabled, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                ownerUserId,
                "replay-owner-" + ownerUserId,
                "Replay owner",
                "FLOW_CONFIGURATOR",
                "noreply",
                true,
                Timestamp.from(Instant.now())
        );
    }

    @Test
    void idempotentReplayReturnsCachedReplyWithoutUnexpectedRollback() {
        UUID conversationId = assistantChatService.createConversation(ownerUserId).getId();

        // Turn 1: persist the keyed user message, then the matching agent reply.
        assertTrue(assistantChatService.persistUserMessage(conversationId, "hi", "replay-key").isEmpty());
        assistantChatService.saveAgentReply(conversationId, "cached agent reply");

        // Turn 2: same key replayed — the unique index conflicts; the recovery read returns the cached reply.
        Optional<String> reply = assistantChatService.persistUserMessage(conversationId, "hi again", "replay-key");

        assertTrue(reply.isPresent(), "idempotent replay must return the cached success reply");
        assertEquals("cached agent reply", reply.get());
    }
}
