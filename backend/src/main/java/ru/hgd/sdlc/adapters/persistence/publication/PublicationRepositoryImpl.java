package ru.hgd.sdlc.adapters.persistence.publication;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.publication.*;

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
        return publicationRequestRepository.findByEntityTypeAndEntityIdAndVersion(entityType, entityId, version);
    }
    @Override
    public List<PublicationRequest> findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus status) {
        return publicationRequestRepository.findByStatusOrderByCreatedAtDesc(status);
    }
    @Override
    public List<PublicationRequest> findAllRequestsByOrderByCreatedAtDesc() {
        return publicationRequestRepository.findAllByOrderByCreatedAtDesc();
    }
    @Override
    public PublicationRequest saveRequest(PublicationRequest publicationRequest) {
        return publicationRequestRepository.save(publicationRequest);
    }
    @Override
    public PublicationApproval saveApproval(PublicationApproval publicationApproval) {
        return publicationApprovalRepository.save(publicationApproval);
    }
    @Override
    public List<PublicationJob> findJobsByStatusOrderByCreatedAtDesc(PublicationJobStatus status) {
        return publicationJobRepository.findByStatusOrderByCreatedAtDesc(status);
    }
    @Override
    public List<PublicationJob> findAllJobsByOrderByCreatedAtDesc() {
        return publicationJobRepository.findAllByOrderByCreatedAtDesc();
    }
    @Override
    public List<PublicationJob> findJobsByRequestIdOrderByCreatedAtDesc(UUID requestId) {
        return publicationJobRepository.findByRequestIdOrderByCreatedAtDesc(requestId);
    }
    @Override
    public PublicationJob saveJob(PublicationJob publicationJob) {
        return publicationJobRepository.save(publicationJob);
    }
}
