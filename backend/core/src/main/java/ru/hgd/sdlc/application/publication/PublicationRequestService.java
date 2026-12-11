package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.UUID;

import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_ERROR;
import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_STEP;

@Service
public class PublicationRequestService {
    private final PublicationRepository publicationRepository;
    private final CatalogMirrorCleanupStore catalogPublications;

    public PublicationRequestService(PublicationRepository publicationRepository,
            CatalogMirrorCleanupStore catalogPublications) {
        this.publicationRepository = publicationRepository;
        this.catalogPublications = catalogPublications;
    }

    @Transactional
    public void submit(PublicationEntityType type, String entityId, String version,
            String canonicalName, String actorId) {
        Instant now = Instant.now();
        PublicationRequest request = publicationRepository
                .lockRequest(type, entityId, version)
                .map(existing -> {
                    prepareResubmission(publicationRepository, catalogPublications, existing);
                    return existing;
                })
                .orElseGet(() -> PublicationRequest.builder()
                        .id(UUID.randomUUID())
                        .entityType(type)
                        .entityId(entityId)
                        .version(version)
                        .author(actorId)
                        .approvalCount(0)
                        .requiredApprovals(1)
                        .createdAt(now)
                        .build());
        request.setCanonicalName(canonicalName);
        request.setStatus(PublicationStatus.PENDING_APPROVAL);
        request.setLastError(null);
        request.setUpdatedAt(now);
        publicationRepository.saveRequest(request);
    }

    @Transactional
    public void requireEditableDraft(PublicationEntityType type, String entityId, String version) {
        publicationRepository.lockRequest(type, entityId, version).ifPresent(request -> {
            requirePrResolved(catalogPublications, request.getId());
            if (request.getStatus() == PublicationStatus.PENDING_APPROVAL
                    || request.getStatus() == PublicationStatus.APPROVED
                    || request.getStatus() == PublicationStatus.PUBLISHING
                    || request.getStatus() == PublicationStatus.PUBLISHED) {
                throw new ConflictException("The publication request changed while editing the draft");
            }
        });
    }

    static void requirePrResolved(CatalogMirrorCleanupStore catalogPublications, UUID requestId) {
        if (catalogPublications.hasUnresolvedCatalogPublicationForRequest(requestId)) {
            throw new ConflictException("Wait for the catalog publication to finish or reconcile its pull request before submitting this version again");
        }
    }

    static void prepareResubmission(PublicationRepository publicationRepository,
            CatalogMirrorCleanupStore catalogPublications, PublicationRequest request) {
        requirePrResolved(catalogPublications, request.getId());
        if (request.getStatus() == PublicationStatus.FAILED && PR_CLOSED_ERROR.equals(request.getLastError())) {
            // Older closures only recorded the outcome on the request. Retain it when the request is reused.
            publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).stream().findFirst()
                    .filter(job -> job.getStatus() == PublicationJobStatus.COMPLETED
                            && !PR_CLOSED_STEP.equals(job.getStep()) && job.getPrUrl() != null && !job.getPrUrl().isBlank())
                    .ifPresent(job -> {
                        job.setStep(PR_CLOSED_STEP);
                        publicationRepository.saveJob(job);
                    });
        }
    }
}
