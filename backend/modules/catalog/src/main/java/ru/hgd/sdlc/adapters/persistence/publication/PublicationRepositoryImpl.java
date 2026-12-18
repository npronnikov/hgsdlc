package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.publication.*;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class PublicationRepositoryImpl implements PublicationRepository {
    private final PublicationRequestJpaRepository publicationRequestRepository;
    private final PublicationApprovalJpaRepository publicationApprovalRepository;
    private final PublicationJobJpaRepository publicationJobRepository;
    public PublicationRepositoryImpl(
            PublicationRequestJpaRepository publicationRequestRepository,
            PublicationApprovalJpaRepository publicationApprovalRepository,
            PublicationJobJpaRepository publicationJobRepository
    ) {
        this.publicationRequestRepository = publicationRequestRepository;
        this.publicationApprovalRepository = publicationApprovalRepository;
        this.publicationJobRepository = publicationJobRepository;
    }
    @Override
    public Optional<PublicationRequest> findRequestByEntityTypeAndEntityIdAndVersion(
            PublicationEntityType entityType,
            String entityId,
            String version
    ) {
        return publicationRequestRepository.findByEntityTypeAndEntityIdAndVersion(entityType, entityId, version).map(PublicationRequestPersistenceEntity::toDomain);
    }
    @Override
    public Optional<PublicationRequest> lockRequest(PublicationEntityType entityType, String entityId, String version) {
        return publicationRequestRepository.lockByKey(entityType, entityId, version).map(PublicationRequestPersistenceEntity::toDomain);
    }
    @Override
    public List<PublicationRequest> findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus status) {
        return publicationRequestRepository.findByStatusOrderByCreatedAtDesc(status).stream().map(PublicationRequestPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<PublicationRequest> findAllRequestsByOrderByCreatedAtDesc() {
        return publicationRequestRepository.findAllByOrderByCreatedAtDesc().stream().map(PublicationRequestPersistenceEntity::toDomain).toList();
    }
    @Override
    public PublicationRequest saveRequest(PublicationRequest publicationRequest) {
        return publicationRequestRepository.save(PublicationRequestPersistenceEntity.fromDomain(publicationRequest)).toDomain();
    }
    @Override
    public int claimForApproval(UUID id, Instant now) {
        return publicationRequestRepository.claimForApproval(
                id, now, PublicationStatus.PENDING_APPROVAL, PublicationStatus.APPROVED);
    }
    @Override
    public int transitionIfCurrent(UUID id, Instant now, Collection<PublicationStatus> current, PublicationStatus target) {
        return publicationRequestRepository.transitionIfCurrent(id, now, current, target);
    }
    @Override
    public PublicationApproval saveApproval(PublicationApproval publicationApproval) {
        return publicationApprovalRepository.save(PublicationApprovalPersistenceEntity.fromDomain(publicationApproval)).toDomain();
    }
    @Override
    public List<PublicationApproval> findApprovalsByRequestIdOrderByCreatedAtDesc(UUID requestId) {
        return publicationApprovalRepository.findByRequestIdOrderByCreatedAtDesc(requestId).stream().map(PublicationApprovalPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<PublicationJob> findJobsByStatusOrderByCreatedAtDesc(PublicationJobStatus status) {
        return publicationJobRepository.findByStatusOrderByCreatedAtDesc(status).stream().map(PublicationJobPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<PublicationJob> findAllJobsByOrderByCreatedAtDesc() {
        return publicationJobRepository.findAllByOrderByCreatedAtDesc().stream().map(PublicationJobPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<PublicationJob> findJobsByRequestIdOrderByCreatedAtDesc(UUID requestId) {
        return publicationJobRepository.findByRequestIdOrderByCreatedAtDesc(requestId).stream().map(PublicationJobPersistenceEntity::toDomain).toList();
    }
    @Override
    public PublicationJob saveJob(PublicationJob publicationJob) {
        return publicationJobRepository.save(PublicationJobPersistenceEntity.fromDomain(publicationJob)).toDomain();
    }
}
