package ru.hgd.sdlc.assistant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies the warmth-gated history re-feed: persisted history is glued into
 * the prompt ONLY when the ACP session is cold (includeHistory=true); on a warm
 * session the builder receives an empty history (the thread already lives in
 * the ACP sessionId). The first-message title side effect fires regardless.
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
        AssistantConversationEntity conv = AssistantConversationEntity.builder()
                .id(convId).ownerUserId(owner).title("New chat")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        // two prior messages, newest-first (as the repo returns them)
        when(chatMessageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(convId))
                .thenReturn(List.of(msg("agent", "second"), msg("user", "first")));
        when(promptBuilder.build(any(), any(), any(), any())).thenReturn("composed");

        service.buildPromptWithHistory(convId, user, context("hello?"), true, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AssistantChatMessageEntity>> cap = ArgumentCaptor.forClass(List.class);
        verify(promptBuilder, times(1)).build(cap.capture(), any(), any(), any());
        List<AssistantChatMessageEntity> fed = cap.getValue();
        assertEquals(2, fed.size(), "cold session must re-feed full history: " + fed);
        // chronological order: first -> second
        assertEquals("first", fed.get(0).getContent());
        assertEquals("second", fed.get(1).getContent());
    }

    @Test
    void historySkippedWhenSessionWarm() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        User user = User.builder().id(owner).build();
        AssistantConversationEntity conv = AssistantConversationEntity.builder()
                .id(convId).ownerUserId(owner).title("New chat")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        when(chatMessageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(convId))
                .thenReturn(List.of(msg("agent", "second"), msg("user", "first")));
        when(promptBuilder.build(any(), any(), any(), any())).thenReturn("composed");

        service.buildPromptWithHistory(convId, user, context("hello?"), false, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AssistantChatMessageEntity>> cap = ArgumentCaptor.forClass(List.class);
        verify(promptBuilder, times(1)).build(cap.capture(), any(), any(), any());
        assertTrue(cap.getValue().isEmpty(),
                "warm session must NOT re-feed history (thread is in the ACP session): " + cap.getValue());
    }

    @Test
    void firstMessageTitleSetRegardlessOfWarm() {
        UUID owner = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        User user = User.builder().id(owner).build();
        AssistantConversationEntity conv = AssistantConversationEntity.builder()
                .id(convId).ownerUserId(owner).title("New chat")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(conversationRepository.findById(convId)).thenReturn(Optional.of(conv));
        // no prior messages -> first message
        when(chatMessageRepository.findTop20ByConversationIdOrderByCreatedAtDesc(convId))
                .thenReturn(List.of());
        when(promptBuilder.build(any(), any(), any(), any())).thenReturn("composed");

        // warm session, but first message -> title side effect still fires
        service.buildPromptWithHistory(convId, user, context("what is the run status?"), false, null);

        verify(conversationRepository, times(1)).save(conv);
        assertTrue(conv.getTitle().startsWith("what is the run status"),
                "title derived from first message: " + conv.getTitle());
    }

    private static AssistantChatMessageEntity msg(String role, String content) {
        return AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .role(role).content(content).createdAt(Instant.now()).build();
    }

    private static ChatContext context(String message) {
        return new ChatContext(
                message,
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/run-console", "view", null, null),
                List.of(),
                List.of());
    }
}
