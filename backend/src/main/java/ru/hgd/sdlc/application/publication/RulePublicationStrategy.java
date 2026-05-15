package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleApprovalStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationDecision;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.UUID;

@Component
public class RulePublicationStrategy {

    private final PublicationRepository publicationRepository;
    private final RuleRepository ruleRepository;
    private final PublicationPipeline publicationPipeline;

    public RulePublicationStrategy(
            PublicationRepository publicationRepository,
            RuleRepository ruleRepository,
            PublicationPipeline publicationPipeline
    ) {
        this.publicationRepository = publicationRepository;
        this.ruleRepository = ruleRepository;
        this.publicationPipeline = publicationPipeline;
    }

    @Transactional
    public void upsertRequest(RuleVersion rule, String actorId) {
        Instant now = Instant.now();
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, rule.getRuleId(), rule.getVersion())
                .orElseGet(() -> PublicationRequest.builder()
                        .id(UUID.randomUUID())
                        .entityType(PublicationEntityType.RULE)
                        .entityId(rule.getRuleId())
                        .version(rule.getVersion())
                        .canonicalName(rule.getCanonicalName())
                        .author(actorId)
                        .approvalCount(0)
                        .requiredApprovals(1)
                        .createdAt(now)
                        .build());
        request.setCanonicalName(rule.getCanonicalName());
        request.setStatus(PublicationStatus.PENDING_APPROVAL);
        request.setLastError(null);
        request.setUpdatedAt(now);
        publicationRepository.saveRequest(request);
    }

    @Transactional
    public RuleVersion approve(String ruleId, String version, User approver) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, ruleId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for rule: " + ruleId + "@" + version));
        RuleVersion rule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));

        requireApprover(approver);
        String approverId = approver.getUsername();
        if (approverId != null && approverId.equalsIgnoreCase(request.getAuthor())) {
            throw new ValidationException("Self-approval is not allowed");
        }
        if (request.getStatus() != PublicationStatus.PENDING_APPROVAL) {
            throw new ValidationException("Publication request is not pending approval");
        }

        Instant now = Instant.now();
        request.setStatus(PublicationStatus.APPROVED);
        request.setApprovalCount(request.getApprovalCount() + 1);
        request.setUpdatedAt(now);
        request.setLastError(null);
        publicationRepository.saveRequest(request);

        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(approverId)
                .decision(PublicationDecision.APPROVE)
                .comment("approved")
                .createdAt(now)
                .build());

        return runPublishJob(rule, request, approverId);
    }

    @Transactional
    public RuleVersion reject(String ruleId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, ruleId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for rule: " + ruleId + "@" + version));
        RuleVersion rule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));

        request.setStatus(PublicationStatus.REJECTED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(reason);
        publicationRepository.saveRequest(request);

        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(approver.getUsername())
                .decision(PublicationDecision.REJECT)
                .comment(reason)
                .createdAt(Instant.now())
                .build());

        rule.setPublicationStatus(PublicationStatus.REJECTED);
        rule.setLastPublishError(reason);
        rule.setSavedAt(Instant.now());
        rule.setSavedBy(approver.getUsername());
        return ruleRepository.save(rule);
    }

    @Transactional
    public RuleVersion retry(String ruleId, String version, User user) {
        requireApprover(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, ruleId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for rule: " + ruleId + "@" + version));
        RuleVersion rule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));

        if (request.getStatus() != PublicationStatus.FAILED && request.getStatus() != PublicationStatus.APPROVED) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);
        return runPublishJob(rule, request, user.getUsername());
    }

    private RuleVersion runPublishJob(RuleVersion rule, PublicationRequest request, String actor) {
        Instant now = Instant.now();
        int attempt = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).size() + 1;
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .entityType(PublicationEntityType.RULE)
                .entityId(rule.getRuleId())
                .version(rule.getVersion())
                .status(PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(attempt)
                .startedAt(now)
                .createdAt(now)
                .build();
        publicationRepository.saveJob(job);

        rule.setPublicationStatus(PublicationStatus.PUBLISHING);
        rule.setLastPublishError(null);
        rule.setSavedAt(now);
        rule.setSavedBy(actor);
        ruleRepository.save(rule);

        try {
            PublicationPipeline.PublishResult publishResult = publicationPipeline.publishRule(rule, job);
            job.setStatus(PublicationJobStatus.COMPLETED);
            job.setStep("completed");
            job.setCommitSha(publishResult.commitSha());
            job.setPrUrl(publishResult.prUrl());
            job.setPrNumber(publishResult.prNumber());
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);

            request.setStatus(publishResult.awaitingMerge() ? PublicationStatus.PUBLISHING : PublicationStatus.PUBLISHED);
            request.setUpdatedAt(Instant.now());
            request.setLastError(null);
            publicationRepository.saveRequest(request);

            rule.setPublishedCommitSha(publishResult.commitSha());
            rule.setPublishedPrUrl(publishResult.prUrl());
            rule.setLastPublishError(null);
            rule.setSourcePath("rules/" + rule.getRuleId() + "/" + rule.getVersion());
            rule.setSourceRef(publishResult.sourceRef());
            if (!publishResult.awaitingMerge()) {
                rule.setPublicationStatus(PublicationStatus.PUBLISHED);
                rule.setStatus(RuleStatus.PUBLISHED);
                rule.setApprovalStatus(RuleApprovalStatus.PUBLISHED);
                if (rule.getApprovedAt() == null) {
                    rule.setApprovedAt(Instant.now());
                }
                if (rule.getPublishedAt() == null) {
                    rule.setPublishedAt(Instant.now());
                }
            }
            return ruleRepository.save(rule);
        } catch (Exception ex) {
            String error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            job.setStatus(PublicationJobStatus.FAILED);
            job.setStep("failed");
            job.setError(error);
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);

            request.setStatus(PublicationStatus.FAILED);
            request.setUpdatedAt(Instant.now());
            request.setLastError(error);
            publicationRepository.saveRequest(request);

            rule.setPublicationStatus(PublicationStatus.FAILED);
            rule.setLastPublishError(error);
            ruleRepository.save(rule);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private void requireApprover(User user) {
        if (user == null || !user.hasAnyRole(Role.TECH_APPROVER, Role.ADMIN)) {
            throw new ValidationException("Approver role is required");
        }
    }
}
