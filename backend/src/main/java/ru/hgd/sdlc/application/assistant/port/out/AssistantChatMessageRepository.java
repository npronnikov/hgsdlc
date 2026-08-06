package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import java.util.List;
import java.util.UUID;

public interface AssistantChatMessageRepository {
    AssistantChatMessageEntity save(AssistantChatMessageEntity message);

    List<AssistantChatMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    List<AssistantChatMessageEntity> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId);

    void deleteByConversationId(UUID conversationId);
}
