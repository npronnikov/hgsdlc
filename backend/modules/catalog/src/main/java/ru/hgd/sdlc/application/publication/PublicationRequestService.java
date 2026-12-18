package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationDecision;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_ERROR;
import static ru.hgd.sdlc.domain.publication.PublicationJob.PR_CLOSED_STEP;

@Service
public class PublicationRequestService {
    private final PublicationRepository publicationRepository;
    private final CatalogPublicationStateStore catalogPublications;

    public PublicationRequestService(PublicationRepository publicationRepository,
            CatalogPublicationStateStore catalogPublications) {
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

    static void requirePrResolved(CatalogPublicationStateStore catalogPublications, UUID requestId) {
        if (catalogPublications.hasUnresolvedCatalogPublicationForRequest(requestId)) {
            throw new ConflictException("Wait for the catalog publication to finish or reconcile its pull request before submitting this version again");
        }
    }

    static void prepareResubmission(PublicationRepository publicationRepository,
            CatalogPublicationStateStore catalogPublications, PublicationRequest request) {
        requirePrResolved(catalogPublications, request.getId());
        if (publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).stream().findFirst()
                .filter(job -> PublicationJob.PR_COMMIT_MISMATCH_STEP.equals(job.getStep())).isPresent()) {
            throw new ConflictException("The merged PR contains a different publication commit; create a new version");
        }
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

    static PublicationApproval latestApprove(PublicationRepository repository, UUID requestId) {
        return repository.findApprovalsByRequestIdOrderByCreatedAtDesc(requestId).stream()
                .filter(candidate -> candidate.getDecision() == PublicationDecision.APPROVE)
                .findFirst()
                .orElse(null);
    }

    static String claimApproval(PublicationRepository repository, CatalogPublicationStateStore catalogPublications,
            PublicationRequest request, User approver) {
        requireApprover(approver);
        PublicationRequest current = lockCurrentRequest(repository, request);
        String approverId = approver.getUsername();
        if (approverId != null && approverId.equalsIgnoreCase(current.getAuthor())) {
            throw new ValidationException("Self-approval is not allowed");
        }
        requirePrResolved(catalogPublications, current.getId());
        Instant now = Instant.now();
        int claimed = repository.claimForApproval(request.getId(), now);
        if (claimed == 0) {
            throw new ValidationException("Publication request is not pending approval");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setApprovalCount(current.getApprovalCount() + 1);
        request.setUpdatedAt(now);
        request.setLastError(null);
        repository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(approverId)
                .decision(PublicationDecision.APPROVE)
                .comment("approved")
                .createdAt(now)
                .build());
        return approverId;
    }

    static PublicationRequest lockCurrentRequest(PublicationRepository repository, PublicationRequest snapshot) {
        return repository.lockRequest(snapshot.getEntityType(), snapshot.getEntityId(), snapshot.getVersion())
                .filter(request -> request.getId().equals(snapshot.getId()))
                .orElseThrow(() -> new ConflictException("The publication request changed"));
    }

    static PublicationJob startJob(PublicationRepository repository, CatalogPublicationStateStore catalogPublications,
            PublicationEntityType type,
            String entityId,
            String version,
            PublicationRequest request,
            String step
    ) {
        requirePrResolved(catalogPublications, request.getId());
        Instant now = Instant.now();
        int claimed = repository.transitionIfCurrent(
                request.getId(),
                now,
                List.of(PublicationStatus.APPROVED),
                PublicationStatus.PUBLISHING);
        if (claimed == 0) {
            throw new ConflictException("Publication is already in progress or no longer approved");
        }
        request.setStatus(PublicationStatus.PUBLISHING);
        request.setUpdatedAt(now);
        request.setLastError(null);

        int attempt = repository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).size() + 1;
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .entityType(type)
                .entityId(entityId)
                .version(version)
                .status(PublicationJobStatus.RUNNING)
                .step(step)
                .attemptNo(attempt)
                .startedAt(now)
                .createdAt(now)
                .build();
        repository.saveJob(job);
        return job;
    }

    static void completeJob(PublicationRepository repository,
            PublicationJob job,
            PublicationRequest request,
            Outcome result
    ) {
        job.setStatus(PublicationJobStatus.COMPLETED);
        job.setStep("completed");
        job.setError(null);
        job.setCommitSha(result.commitSha());
        job.setPrUrl(result.prUrl());
        job.setPrNumber(result.prNumber());
        job.setFinishedAt(Instant.now());
        repository.saveJob(job);
        request.setStatus(result.awaitingMerge() ? PublicationStatus.PUBLISHING : PublicationStatus.PUBLISHED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        repository.saveRequest(request);
    }

    static void failJob(PublicationRepository repository, PublicationJob job, PublicationRequest request, String error,
            boolean remoteMutationMayHaveStarted) {
        job.setStatus(PublicationJobStatus.FAILED);
        if (!remoteMutationMayHaveStarted) {
            job.setStep("failed");
        }
        job.setError(error);
        job.setFinishedAt(Instant.now());
        repository.saveJob(job);
        request.setStatus(PublicationStatus.FAILED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(error);
        repository.saveRequest(request);
    }

    static void requireApprover(User user) {
        if (user == null || !user.hasAnyRole(Role.FLOW_CONFIGURATOR, Role.ADMIN)) {
            throw new ValidationException("Approver role is required");
        }
    }

    static boolean isTeamScope(String scope) {
        return scope != null && "team".equals(scope.trim().toLowerCase(Locale.ROOT));
    }

    record Outcome(String commitSha, String prUrl, Integer prNumber, String sourceRef, boolean awaitingMerge) {}
}
