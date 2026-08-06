package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import java.util.List;
import java.util.UUID;

public interface AssistantChatMessageJpaRepository extends JpaRepository<AssistantChatMessageEntity, UUID> {
    List<AssistantChatMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    List<AssistantChatMessageEntity> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId);

    void deleteByConversationId(UUID conversationId);
}
