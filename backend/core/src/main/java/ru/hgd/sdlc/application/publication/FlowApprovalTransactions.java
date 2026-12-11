package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationApproval;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;

@Service
public class FlowApprovalTransactions {
    private final PublicationRepository publications;
    private final WorkflowRepository workflows;
    private final CatalogMirrorCleanupStore catalogPublications;

    public FlowApprovalTransactions(PublicationRepository publications, WorkflowRepository workflows,
            CatalogMirrorCleanupStore catalogPublications) {
        this.publications = publications;
        this.workflows = workflows;
        this.catalogPublications = catalogPublications;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String approve(PublicationRequest request, User approver) {
        return PublicationRequestService.claimApproval(publications, catalogPublications, request, approver);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startTeam(FlowVersion flow, PublicationRequest request, String actor) {
        return start(publications, workflows, catalogPublications, flow, request, actor, "prepare");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FlowVersion completeTeam(FlowVersion flow, PublicationRequest request, PublicationJob job, String actor) {
        return complete(publications, workflows, flow, request, job,
                new PublicationRequestService.Outcome(null, null, null, PublicationJob.DB_SOURCE_REF, false), actor);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failTeam(FlowVersion flow, PublicationRequest request, PublicationJob job, String error) {
        fail(publications, workflows, flow, request, job, error, false);
    }

    static PublicationJob start(PublicationRepository publications, WorkflowRepository workflows,
            CatalogMirrorCleanupStore catalogPublications, FlowVersion flow, PublicationRequest request,
            String actor, String step) {
        flow.setPublicationStatus(PublicationStatus.PUBLISHING);
        flow.setLastPublishError(null);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(actor);
        if (flow.getApprovedBy() == null) {
            PublicationApproval approval = PublicationRequestService.latestApprove(publications, request.getId());
            if (approval != null) {
                flow.setApprovedBy(approval.getApprover());
                flow.setApprovedAt(approval.getCreatedAt());
            }
        }
        workflows.save(flow);
        return PublicationRequestService.startJob(publications, catalogPublications, PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(), request, step);
    }

    static FlowVersion complete(PublicationRepository publications, WorkflowRepository workflows,
            FlowVersion flow,
            PublicationRequest request,
            PublicationJob job,
            PublicationRequestService.Outcome result,
            String approverId
    ) {
        FlowVersion persistedFlow = workflows
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flow.getFlowId(), flow.getVersion())
                .orElse(flow);
        PublicationRequestService.completeJob(publications, job, request, result);
        persistedFlow.setPublishedCommitSha(result.commitSha());
        persistedFlow.setPublishedPrUrl(result.prUrl());
        persistedFlow.setLastPublishError(null);
        persistedFlow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
        persistedFlow.setSourceRef(result.sourceRef());
        if (result.awaitingMerge()) {
            persistedFlow.setPublicationStatus(PublicationStatus.PUBLISHING);
        } else {
            persistedFlow.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedFlow.setStatus(FlowStatus.PUBLISHED);
            persistedFlow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
            DirectFlowPublicationService.recordFlowChecksum(persistedFlow);
            if (persistedFlow.getApprovedBy() == null) persistedFlow.setApprovedBy(approverId);
            if (persistedFlow.getApprovedAt() == null) persistedFlow.setApprovedAt(Instant.now());
            if (persistedFlow.getPublishedAt() == null) persistedFlow.setPublishedAt(Instant.now());
        }
        return workflows.save(persistedFlow);
    }

    static FlowVersion fail(PublicationRepository publications, WorkflowRepository workflows,
            FlowVersion flow,
            PublicationRequest request,
            PublicationJob job,
            String error,
            boolean remoteMutationMayHaveStarted
    ) {
        FlowVersion persistedFlow = workflows
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flow.getFlowId(), flow.getVersion())
                .orElse(flow);
        PublicationRequestService.failJob(publications, job, request, error, remoteMutationMayHaveStarted);
        persistedFlow.setPublicationStatus(PublicationStatus.FAILED);
        persistedFlow.setLastPublishError(error);
        return workflows.save(persistedFlow);
    }
}
