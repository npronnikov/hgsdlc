package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

public interface AssistantTurnHistory {
    AssistantConversationEntity requireAssistantKind(UUID conversationId, UUID ownerUserId);

    Optional<String> findIdempotentReply(UUID conversationId, String idempotencyKey);

    Optional<String> persistUserMessage(UUID conversationId, String message, String idempotencyKey);

    Optional<String> persistOwnedUserMessage(UUID conversationId, UUID actor, String message, String idempotencyKey);

    String saveAgentReply(UUID conversationId, String agentContent, String idempotencyKey);

    String saveAgentReply(UUID conversationId, String agentContent, boolean errorFlag, String idempotencyKey);

    String buildPromptWithHistory(UUID conversationId, User user, ChatContext context, boolean includeHistory,
            ContextDedup dedup);
}
