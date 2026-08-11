package ru.hgd.sdlc.adapters.persistence.assistant;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class AssistantConversationRepositoryImpl implements AssistantConversationRepository {
    private final AssistantConversationJpaRepository repository;

    public AssistantConversationRepositoryImpl(AssistantConversationJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public AssistantConversationEntity save(AssistantConversationEntity conversation) {
        return repository.save(conversation);
    }

    @Override
    public Optional<AssistantConversationEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<AssistantConversationEntity> findByGateId(UUID gateId) {
        return repository.findByGateId(gateId);
    }

    @Override
    public List<AssistantConversationEntity> findByOwnerUserIdOrderByUpdatedAtDesc(UUID ownerUserId) {
        return repository.findByOwnerUserIdOrderByUpdatedAtDesc(ownerUserId);
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }

    @Override
    public void deleteByGateIdIn(Collection<UUID> gateIds) {
        if (gateIds != null && !gateIds.isEmpty()) {
            repository.deleteByGateIdIn(gateIds);
        }
    }
}
