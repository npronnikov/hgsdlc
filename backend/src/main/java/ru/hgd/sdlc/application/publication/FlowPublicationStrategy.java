package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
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
public class FlowPublicationStrategy {

    private final PublicationRepository publicationRepository;
    private final WorkflowRepository workflowRepository;
    private final PublicationPipeline publicationPipeline;

    public FlowPublicationStrategy(
            PublicationRepository publicationRepository,
            WorkflowRepository workflowRepository,
            PublicationPipeline publicationPipeline
    ) {
        this.publicationRepository = publicationRepository;
        this.workflowRepository = workflowRepository;
        this.publicationPipeline = publicationPipeline;
    }

    @Transactional
    public void upsertRequest(FlowVersion flow, String actorId) {
        Instant now = Instant.now();
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion())
                .orElseGet(() -> PublicationRequest.builder()
                        .id(UUID.randomUUID())
                        .entityType(PublicationEntityType.FLOW)
                        .entityId(flow.getFlowId())
                        .version(flow.getVersion())
                        .canonicalName(flow.getCanonicalName())
                        .author(actorId)
                        .approvalCount(0)
                        .requiredApprovals(1)
                        .createdAt(now)
                        .build());
        request.setCanonicalName(flow.getCanonicalName());
        request.setStatus(PublicationStatus.PENDING_APPROVAL);
        request.setLastError(null);
        request.setUpdatedAt(now);
        publicationRepository.saveRequest(request);
    }

    @Transactional
    public FlowVersion approve(String flowId, String version, User approver) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));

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

        return runPublishJob(flow, request, approverId);
    }

    @Transactional
    public FlowVersion reject(String flowId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));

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

        flow.setPublicationStatus(PublicationStatus.REJECTED);
        flow.setLastPublishError(reason);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(approver.getUsername());
        return workflowRepository.save(flow);
    }

    @Transactional
    public FlowVersion retry(String flowId, String version, User user) {
        requireApprover(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));

        if (request.getStatus() != PublicationStatus.FAILED && request.getStatus() != PublicationStatus.APPROVED) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);
        return runPublishJob(flow, request, user.getUsername());
    }

    private FlowVersion runPublishJob(FlowVersion flow, PublicationRequest request, String actor) {
        Instant now = Instant.now();
        int attempt = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).size() + 1;
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .entityType(PublicationEntityType.FLOW)
                .entityId(flow.getFlowId())
                .version(flow.getVersion())
                .status(PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(attempt)
                .startedAt(now)
                .createdAt(now)
                .build();
        publicationRepository.saveJob(job);

        flow.setPublicationStatus(PublicationStatus.PUBLISHING);
        flow.setLastPublishError(null);
        flow.setSavedAt(now);
        flow.setSavedBy(actor);
        workflowRepository.save(flow);

        try {
            PublicationPipeline.PublishResult publishResult = publicationPipeline.publishFlow(flow, job);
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

            flow.setPublishedCommitSha(publishResult.commitSha());
            flow.setPublishedPrUrl(publishResult.prUrl());
            flow.setLastPublishError(null);
            flow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
            flow.setSourceRef(publishResult.sourceRef());
            if (!publishResult.awaitingMerge()) {
                flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                flow.setStatus(FlowStatus.PUBLISHED);
                flow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
                if (flow.getApprovedAt() == null) {
                    flow.setApprovedAt(Instant.now());
                }
                if (flow.getPublishedAt() == null) {
                    flow.setPublishedAt(Instant.now());
                }
            }
            return workflowRepository.save(flow);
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

            flow.setPublicationStatus(PublicationStatus.FAILED);
            flow.setLastPublishError(error);
            workflowRepository.save(flow);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private void requireApprover(User user) {
        if (user == null || !user.hasAnyRole(Role.TECH_APPROVER, Role.ADMIN)) {
            throw new ValidationException("Approver role is required");
        }
    }
}
