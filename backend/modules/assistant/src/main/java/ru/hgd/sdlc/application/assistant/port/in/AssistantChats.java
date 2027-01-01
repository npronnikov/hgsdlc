package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import ru.hgd.sdlc.domain.auth.User;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Authorized conversation management and history reads. */
public interface AssistantChats {
    record Cursor(Instant at, UUID id) {}
    record ConversationPage(List<AssistantConversationEntity> rows, Cursor nextCursor) {}
    record MessagePage(List<AssistantChatMessageEntity> rows, Cursor nextCursor) {}

    ConversationPage listConversations(UUID ownerUserId, Integer limit, Cursor before, String contextKey);
    AssistantConversationEntity createConversation(UUID ownerUserId, String contextKey);
    AssistantConversationEntity requireReadableConversation(UUID conversationId, User user);
    void bindDraft(UUID conversationId, UUID ownerUserId, String contextKey);
    MessagePage getMessages(UUID conversationId, UUID ownerUserId, Integer limit, Cursor before);
    AssistantConversationEntity renameConversation(UUID conversationId, UUID ownerUserId, String title);
    void deleteConversation(UUID conversationId, UUID ownerUserId);
    AssistantConversationEntity requireAssistantKind(UUID conversationId, UUID ownerUserId);
    int sweepExpiredConversations();
}
