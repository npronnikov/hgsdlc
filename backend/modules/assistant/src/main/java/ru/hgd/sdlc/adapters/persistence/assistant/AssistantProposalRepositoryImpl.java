package ru.hgd.sdlc.adapters.persistence.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.assistant.ProposalStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
@RequiredArgsConstructor
public class AssistantProposalRepositoryImpl implements AssistantProposalRepository {
    private final AssistantProposalJpaRepository repository;

    @Override
    public AssistantProposalEntity save(AssistantProposalEntity proposal) {
        return repository.save(AssistantProposalPersistenceEntity.fromDomain(proposal)).toDomain();
    }

    @Override
    public Optional<AssistantProposalEntity> findById(UUID id) {
        return repository.findById(id).map(AssistantProposalPersistenceEntity::toDomain);
    }

    @Override
    public List<AssistantProposalEntity> findByOwnerUserIdAndConversationId(UUID ownerUserId, UUID conversationId) {
        return repository.findByOwnerUserIdAndConversationIdOrderByCreatedAtAsc(ownerUserId, conversationId).stream().map(AssistantProposalPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<AssistantProposalEntity> findPendingByOwnerUserId(UUID ownerUserId) {
        return repository.findPendingByOwnerUserIdWithLiveConversation(ownerUserId, ProposalStatus.PENDING).stream().map(AssistantProposalPersistenceEntity::toDomain).toList();
    }
}
