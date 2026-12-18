package ru.hgd.sdlc.adapters.persistence.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantGateLinks;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.assistant.ConversationKind;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
@RequiredArgsConstructor
public class AssistantConversationRepositoryImpl implements AssistantConversationRepository {
    private final AssistantConversationJpaRepository repository;
    private final AssistantGateLinks gateConversationLinkRepository;
    @Autowired(required = false)
    private AssistantConversationCleanup ownedCleanup;

    @Override
    public AssistantConversationEntity save(AssistantConversationEntity conversation) {
        return repository.save(AssistantConversationPersistenceEntity.fromDomain(conversation)).toDomain();
    }

    @Override
    public Optional<AssistantConversationEntity> findById(UUID id) {
        return repository.findByIdAndDeletedAtIsNull(id).map(AssistantConversationPersistenceEntity::toDomain);
    }

    @Override
    public List<AssistantConversationEntity> findByOwnerUserIdOrderByUpdatedAtDesc(UUID ownerUserId) {
        return repository.findByOwnerUserIdAndDeletedAtIsNullOrderByUpdatedAtDesc(ownerUserId).stream().map(AssistantConversationPersistenceEntity::toDomain).toList();
    }

    // LC-1 soft-delete: mark deleted_at; the row and its messages stay for audit.
    @Override
    public void deleteById(UUID id) {
        if (ownedCleanup != null) {
            ownedCleanup.delete(List.of(id), Instant.now());
            return;
        }
        repository.findById(id).ifPresent(conversation -> {
            if (conversation.getDeletedAt() == null) {
                conversation.setDeletedAt(Instant.now());
                repository.save(conversation);
            }
        });
    }

    @Override
    public void deleteByIds(Collection<UUID> ids) {
        if (ownedCleanup != null) {
            ownedCleanup.delete(ids, Instant.now());
            return;
        }
        AssistantConversationRepository.super.deleteByIds(ids);
    }

    @Override
    public List<AssistantConversationEntity> findFirstPageByOwnerUserId(
            UUID ownerUserId, ConversationKind kind, String contextKey, int limit) {
        return repository.findFirstPageByOwnerUserId(ownerUserId, kind, contextKey, PageRequest.ofSize(bounded(limit))).stream().map(AssistantConversationPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<AssistantConversationEntity> findPageByOwnerUserIdBefore(
            UUID ownerUserId, ConversationKind kind, String contextKey, Instant beforeUpdatedAt, UUID beforeId, int limit) {
        return repository.findPageByOwnerUserIdBefore(
                ownerUserId, kind, contextKey, beforeUpdatedAt, beforeId, PageRequest.ofSize(bounded(limit))).stream().map(AssistantConversationPersistenceEntity::toDomain).toList();
    }

    @Override
    public long countByOwnerUserId(UUID ownerUserId) {
        return repository.countByOwnerUserIdAndDeletedAtIsNull(ownerUserId);
    }

    @Override
    public long countByOwnerUserIdAndConversationKind(UUID ownerUserId, ConversationKind conversationKind) {
        return repository.countByOwnerUserIdAndConversationKindAndDeletedAtIsNull(ownerUserId, conversationKind);
    }

    @Override
    public void deleteGateLinksByConversationId(UUID conversationId) {
        gateConversationLinkRepository.deleteByConversationId(conversationId);
    }

    @Override
    public int softDeleteByDeadAuthSession(Instant now) {
        return repository.softDeleteByDeadAuthSession(now);
    }

    @Override
    public int softDeleteInactiveAssistantBefore(Instant cutoff, Instant now) {
        return repository.softDeleteInactiveBefore(now, cutoff, ConversationKind.ASSISTANT);
    }

    private static int bounded(int limit) {
        return Math.max(1, Math.min(limit, 200));
    }
}
