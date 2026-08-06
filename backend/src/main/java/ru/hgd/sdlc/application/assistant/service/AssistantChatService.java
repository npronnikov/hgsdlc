package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * DB-only use-case layer for the in-UI assistant. Owns conversation/message
 * persistence, owner-checked reads, history re-feed composition, and the
 * auto-title side effect. Does NOT touch the ACP plugin — the controller
 * orchestrates the agent turn and calls back here to persist.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantChatService {

    /** Max prior messages re-fed to the agent as context on each new turn. */
    public static final int HISTORY_TURNS_FED = 20;

    /** Placeholder title until the first user message renames the conversation. */
    private static final String PLACEHOLDER_TITLE = "New chat";
    /** Max length of an auto-generated title derived from the first user message. */
    private static final int TITLE_MAX_LENGTH = 40;

    private final AssistantConversationRepository conversationRepository;
    private final AssistantChatMessageRepository chatMessageRepository;

    @Transactional(readOnly = true)
    public List<ConversationSummary> listConversations(UUID ownerUserId) {
        return conversationRepository.findByOwnerUserIdOrderByUpdatedAtDesc(ownerUserId).stream()
                .map(c -> new ConversationSummary(c.getId(), c.getTitle(), c.getUpdatedAt()))
                .toList();
    }

    @Transactional
    public UUID createConversation(UUID ownerUserId) {
        Instant now = Instant.now();
        AssistantConversationEntity saved = conversationRepository.save(AssistantConversationEntity.builder()
                .id(UUID.randomUUID())
                .ownerUserId(ownerUserId)
                .title(PLACEHOLDER_TITLE)
                .createdAt(now)
                .updatedAt(now)
                .build());
        return saved.getId();
    }

    @Transactional(readOnly = true)
    public List<AssistantChatMessageEntity> getMessages(UUID conversationId, UUID ownerUserId) {
        requireOwnedConversation(conversationId, ownerUserId);
        return chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    @Transactional
    public void deleteConversation(UUID conversationId, UUID ownerUserId) {
        requireOwnedConversation(conversationId, ownerUserId);
        chatMessageRepository.deleteByConversationId(conversationId);
        conversationRepository.deleteById(conversationId);
    }

    /**
     * Build the prompt to send to the agent: re-feed the last
     * {@link #HISTORY_TURNS_FED} stored messages (in chronological order) under
     * a {@code "## CONVERSATION SO FAR"} header, then append the new user
     * message. Side effect: if this is the first user message and the title is
     * still the placeholder, set the title to a truncated form of the message.
     *
     * <p>Owner-checked: missing OR not-owned conversation throws
     * {@link NotFoundException} (no cross-tenant leak).
     */
    @Transactional
    public String buildPromptWithHistory(UUID conversationId, UUID ownerUserId, String message) {
        AssistantConversationEntity conversation = requireOwnedConversation(conversationId, ownerUserId);
        List<AssistantChatMessageEntity> recent = chatMessageRepository
                .findTop20ByConversationIdOrderByCreatedAtDesc(conversationId);
        List<AssistantChatMessageEntity> chronological = reverse(recent);

        maybeSetTitleFromFirstMessage(conversation, chronological, message);

        return buildPrompt(chronological, message);
    }

    @Transactional
    public void saveMessage(UUID conversationId, String role, String content) {
        chatMessageRepository.save(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role(role)
                .content(content)
                .createdAt(Instant.now())
                .build());
        touchConversationUpdatedAt(conversationId);
    }

    private AssistantConversationEntity requireOwnedConversation(UUID conversationId, UUID ownerUserId) {
        AssistantConversationEntity conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new NotFoundException("Conversation not found: " + conversationId));
        if (!ownerUserId.equals(conversation.getOwnerUserId())) {
            // Missing OR not-owner both 404 -> no cross-tenant leak.
            throw new NotFoundException("Conversation not found: " + conversationId);
        }
        return conversation;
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

    private String buildPrompt(List<AssistantChatMessageEntity> history, String message) {
        StringBuilder sb = new StringBuilder();
        if (history != null && !history.isEmpty()) {
            sb.append("## CONVERSATION SO FAR\n");
            for (AssistantChatMessageEntity msg : history) {
                String roleLabel = "user".equals(msg.getRole()) ? "User" : "Agent";
                sb.append(roleLabel).append(": ").append(msg.getContent()).append("\n\n");
            }
            sb.append("\n");
        }
        sb.append(message == null ? "" : message);
        return sb.toString();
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

    /** Conversation list item returned by {@link #listConversations}. */
    public record ConversationSummary(UUID id, String title, Instant updatedAt) {}
}
