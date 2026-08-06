package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;

import java.util.List;
import java.util.UUID;

@Transactional
public class AssistantChatMessageRepositoryImpl implements AssistantChatMessageRepository {
    private final AssistantChatMessageJpaRepository repository;

    public AssistantChatMessageRepositoryImpl(AssistantChatMessageJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public AssistantChatMessageEntity save(AssistantChatMessageEntity message) {
        return repository.save(message);
    }

    @Override
    public List<AssistantChatMessageEntity> findByConversationIdOrderByCreatedAtAsc(UUID conversationId) {
        return repository.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    @Override
    public List<AssistantChatMessageEntity> findTop20ByConversationIdOrderByCreatedAtDesc(UUID conversationId) {
        return repository.findTop20ByConversationIdOrderByCreatedAtDesc(conversationId);
    }

    @Override
    public void deleteByConversationId(UUID conversationId) {
        repository.deleteByConversationId(conversationId);
    }
}
