package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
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
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PublicationTxService {

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final WorkflowRepository workflowRepository;

    /**
     * PR-merge completion as ONE transaction (audit defect H4): the request and the entity
     * version used to be saved in two independent commits from the poll loop — a failure
     * between them left the request PUBLISHED with the version stuck PUBLISHING forever
     * (no UI exit, mergeCommitSha lost). CAS on PUBLISHING makes the poll idempotent and
     * safe under two schedulers; 0 rows means somebody else already finalized it.
     * The CAS UPDATE already persists request status/updatedAt/lastError, so no extra
     * saveRequest is needed here. approvedBy/approvedAt are stamped from the latest APPROVE
     * decision — the PR path never passes through complete*Publish (awaitingMerge), which
     * is where the direct path stamps them. The stamp is honest: when the request has no
     * APPROVE row, nothing is stamped (no fabricated approval timestamp for an approval
     * that never happened).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void completePrMerge(PublicationRequest snapshot, String defaultBranch, String mergeCommitSha) {
        PublicationRequest request = transitionMergedRequest(snapshot, PublicationStatus.PUBLISHED);
        if (request == null) {
            return;
        }
        Instant now = Instant.now();
        // Stamp only from a real APPROVE row: without one there is no approver and no
        // approval timestamp to record (a fabricated "approved now" would lie in the audit).
        PublicationApproval approval = latestApprove(request.getId());
        String approverId = approval == null ? null : approval.getApprover();
        Instant approvedAt = approval == null ? null : approval.getCreatedAt();
        switch (request.getEntityType()) {
            case SKILL -> skillRepository
                    .findFirstBySkillIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent(skill -> {
                        skill.setStatus(SkillStatus.PUBLISHED);
                        skill.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
                        skill.setPublicationStatus(PublicationStatus.PUBLISHED);
                        skill.setPublishedAt(skill.getPublishedAt() == null ? now : skill.getPublishedAt());
                        skill.setSourceRef(defaultBranch);
                        skill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
                        if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                            skill.setPublishedCommitSha(mergeCommitSha);
                        }
                        if (skill.getChecksum() == null || skill.getChecksum().isBlank()) {
                            skill.setChecksum(ChecksumUtil.sha256(skill.getSkillMarkdown()));
                        }
                        if (approval != null) {
                            if (skill.getApprovedBy() == null) skill.setApprovedBy(approverId);
                            if (skill.getApprovedAt() == null) skill.setApprovedAt(approvedAt);
                        }
                        skillRepository.save(skill);
                    });
            case SUBAGENT -> subagentRepository
                    .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent(subagent -> {
                        subagent.setStatus(SubagentStatus.PUBLISHED);
                        subagent.setApprovalStatus(SubagentApprovalStatus.PUBLISHED);
                        subagent.setPublicationStatus(PublicationStatus.PUBLISHED);
                        subagent.setPublishedAt(subagent.getPublishedAt() == null ? now : subagent.getPublishedAt());
                        subagent.setSourceRef(defaultBranch);
                        subagent.setSourcePath("subagents/" + subagent.getSubagentId() + "/" + subagent.getVersion());
                        if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                            subagent.setPublishedCommitSha(mergeCommitSha);
                        }
                        if (subagent.getChecksum() == null || subagent.getChecksum().isBlank()) {
                            subagent.setChecksum(ChecksumUtil.sha256(subagent.getDefinitionContent()));
                        }
                        if (approval != null) {
                            if (subagent.getApprovedBy() == null) subagent.setApprovedBy(approverId);
                            if (subagent.getApprovedAt() == null) subagent.setApprovedAt(approvedAt);
                        }
                        subagentRepository.save(subagent);
                    });
            case FLOW -> workflowRepository
                    .findFirstByFlowIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent(flow -> {
                        flow.setStatus(FlowStatus.PUBLISHED);
                        flow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
                        flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                        flow.setPublishedAt(flow.getPublishedAt() == null ? now : flow.getPublishedAt());
                        flow.setSourceRef(defaultBranch);
                        flow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
                        if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                            flow.setPublishedCommitSha(mergeCommitSha);
                        }
                        recordFlowChecksum(flow);
                        if (approval != null) {
                            if (flow.getApprovedBy() == null) flow.setApprovedBy(approverId);
                            if (flow.getApprovedAt() == null) flow.setApprovedAt(approvedAt);
                        }
                        workflowRepository.save(flow);
                    });
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPrPollError(PublicationRequest snapshot, String error) {
        if (Objects.equals(snapshot.getLastError(), error)) {
            return;
        }
        PublicationRequest request = transitionMergedRequest(snapshot, PublicationStatus.PUBLISHING);
        if (request != null) {
            request.setLastError(error);
            publicationRepository.saveRequest(request);
        }
    }

    /** PR-closed failure as ONE transaction — same reasoning as {@link #completePrMerge}. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failPrMerge(PublicationRequest snapshot, String error) {
        PublicationRequest request = transitionMergedRequest(snapshot, PublicationStatus.FAILED);
        if (request == null) {
            return;
        }
        request.setLastError(error);
        publicationRepository.saveRequest(request);
        switch (request.getEntityType()) {
            case SKILL -> skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent(skill -> {
                        skill.setPublicationStatus(PublicationStatus.FAILED);
                        skill.setLastPublishError(error);
                        skillRepository.save(skill);
                    });
            case SUBAGENT -> subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent(subagent -> {
                        subagent.setPublicationStatus(PublicationStatus.FAILED);
                        subagent.setLastPublishError(error);
                        subagentRepository.save(subagent);
                    });
            case FLOW -> workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent(flow -> {
                        flow.setPublicationStatus(PublicationStatus.FAILED);
                        flow.setLastPublishError(error);
                        workflowRepository.save(flow);
                    });
        }
    }

    /**
     * Shared preamble of the PR-poll finalizers: reload the request by natural key inside
     * this transaction, then CAS-transition it away from PUBLISHING. Returns null when the
     * request is gone or somebody else already finalized it (idempotent skip).
     */
    private PublicationRequest transitionMergedRequest(PublicationRequest snapshot, PublicationStatus target) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(snapshot.getEntityType(), snapshot.getEntityId(), snapshot.getVersion())
                .orElse(null);
        if (request == null) {
            return null;
        }
        int transitioned = publicationRepository.transitionIfCurrent(
                request.getId(), Instant.now(), List.of(PublicationStatus.PUBLISHING), target);
        return transitioned == 0 ? null : request;
    }

    private PublicationApproval latestApprove(UUID requestId) {
        return publicationRepository.findApprovalsByRequestIdOrderByCreatedAtDesc(requestId).stream()
                .filter(candidate -> candidate.getDecision() == PublicationDecision.APPROVE)
                .findFirst()
                .orElse(null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String approveRequest(PublicationRequest request, User approver) {
        requireApprover(approver);
        String approverId = approver.getUsername();
        if (approverId != null && approverId.equalsIgnoreCase(request.getAuthor())) {
            throw new ValidationException("Self-approval is not allowed");
        }
        Instant now = Instant.now();
        int claimed = publicationRepository.claimForApproval(request.getId(), now);
        if (claimed == 0) {
            throw new ValidationException("Publication request is not pending approval");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setApprovalCount(request.getApprovalCount() + 1);
        request.setUpdatedAt(now);
        request.setLastError(null);
        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(approverId)
                .decision(PublicationDecision.APPROVE)
                .comment("approved")
                .createdAt(now)
                .build());
        return approverId;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void retryRequest(PublicationRequest request) {
        if (request.getStatus() != PublicationStatus.FAILED && request.getStatus() != PublicationStatus.APPROVED) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        Instant now = Instant.now();
        int transitioned = publicationRepository.transitionIfCurrent(
                request.getId(),
                now,
                List.of(PublicationStatus.FAILED, PublicationStatus.APPROVED),
                PublicationStatus.APPROVED);
        if (transitioned == 0) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setUpdatedAt(now);
        request.setLastError(null);
    }

    /**
     * approvedBy/approvedAt are stamped inside start*Publish (before the save) from the
     * latest APPROVE row: the publish pipeline serializes this same in-memory instance
     * into the catalog metadata.yaml, and without the stamp the artifact of record is
     * written pre-approval and forever shows {@code approved_by: ''}. The stamp lives in
     * the same REQUIRES_NEW transaction as the PUBLISHING transition (never in a caller's
     * outer one), and the {@code approvedBy == null} guard makes retries idempotent.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startSkillPublish(SkillVersion skill, PublicationRequest request, String actor) {
        skill.setPublicationStatus(PublicationStatus.PUBLISHING);
        skill.setLastPublishError(null);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(actor);
        if (skill.getApprovedBy() == null) {
            PublicationApproval approval = latestApprove(request.getId());
            if (approval != null) {
                skill.setApprovedBy(approval.getApprover());
                skill.setApprovedAt(approval.getCreatedAt());
            }
        }
        skillRepository.save(skill);
        return startJob(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startSubagentPublish(SubagentVersion subagent, PublicationRequest request, String actor) {
        subagent.setPublicationStatus(PublicationStatus.PUBLISHING);
        subagent.setLastPublishError(null);
        subagent.setSavedAt(Instant.now());
        subagent.setSavedBy(actor);
        if (subagent.getApprovedBy() == null) {
            PublicationApproval approval = latestApprove(request.getId());
            if (approval != null) {
                subagent.setApprovedBy(approval.getApprover());
                subagent.setApprovedAt(approval.getCreatedAt());
            }
        }
        subagentRepository.save(subagent);
        return startJob(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startFlowPublish(FlowVersion flow, PublicationRequest request, String actor) {
        flow.setPublicationStatus(PublicationStatus.PUBLISHING);
        flow.setLastPublishError(null);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(actor);
        if (flow.getApprovedBy() == null) {
            PublicationApproval approval = latestApprove(request.getId());
            if (approval != null) {
                flow.setApprovedBy(approval.getApprover());
                flow.setApprovedAt(approval.getCreatedAt());
            }
        }
        workflowRepository.save(flow);
        return startJob(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SkillVersion completeSkillPublish(
            SkillVersion skill,
            PublicationRequest request,
            PublicationJob job,
            PublicationPipeline.PublishResult result,
            String approverId
    ) {
        SkillVersion persistedSkill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skill.getSkillId(), skill.getVersion())
                .orElse(skill);
        completeJob(job, request, result);
        persistedSkill.setPublishedCommitSha(result.commitSha());
        persistedSkill.setPublishedPrUrl(result.prUrl());
        persistedSkill.setLastPublishError(null);
        persistedSkill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
        persistedSkill.setSourceRef(result.sourceRef());
        if (result.awaitingMerge()) {
            persistedSkill.setPublicationStatus(PublicationStatus.PUBLISHING);
        } else {
            persistedSkill.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedSkill.setStatus(SkillStatus.PUBLISHED);
            persistedSkill.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
            if (persistedSkill.getApprovedBy() == null) persistedSkill.setApprovedBy(approverId);
            if (persistedSkill.getApprovedAt() == null) persistedSkill.setApprovedAt(Instant.now());
            if (persistedSkill.getPublishedAt() == null) persistedSkill.setPublishedAt(Instant.now());
        }
        return skillRepository.save(persistedSkill);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SubagentVersion completeSubagentPublish(
            SubagentVersion subagent,
            PublicationRequest request,
            PublicationJob job,
            PublicationPipeline.PublishResult result,
            String approverId
    ) {
        SubagentVersion persistedSubagent = subagentRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagent.getSubagentId(), subagent.getVersion())
                .orElse(subagent);
        completeJob(job, request, result);
        persistedSubagent.setPublishedCommitSha(result.commitSha());
        persistedSubagent.setPublishedPrUrl(result.prUrl());
        persistedSubagent.setLastPublishError(null);
        persistedSubagent.setSourcePath("subagents/" + subagent.getSubagentId() + "/" + subagent.getVersion());
        persistedSubagent.setSourceRef(result.sourceRef());
        if (result.awaitingMerge()) {
            persistedSubagent.setPublicationStatus(PublicationStatus.PUBLISHING);
        } else {
            persistedSubagent.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedSubagent.setStatus(SubagentStatus.PUBLISHED);
            persistedSubagent.setApprovalStatus(SubagentApprovalStatus.PUBLISHED);
            if (persistedSubagent.getApprovedBy() == null) persistedSubagent.setApprovedBy(approverId);
            if (persistedSubagent.getApprovedAt() == null) persistedSubagent.setApprovedAt(Instant.now());
            if (persistedSubagent.getPublishedAt() == null) persistedSubagent.setPublishedAt(Instant.now());
        }
        return subagentRepository.save(persistedSubagent);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FlowVersion completeFlowPublish(
            FlowVersion flow,
            PublicationRequest request,
            PublicationJob job,
            PublicationPipeline.PublishResult result,
            String approverId
    ) {
        FlowVersion persistedFlow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flow.getFlowId(), flow.getVersion())
                .orElse(flow);
        completeJob(job, request, result);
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
            recordFlowChecksum(persistedFlow);
            if (persistedFlow.getApprovedBy() == null) persistedFlow.setApprovedBy(approverId);
            if (persistedFlow.getApprovedAt() == null) persistedFlow.setApprovedAt(Instant.now());
            if (persistedFlow.getPublishedAt() == null) persistedFlow.setPublishedAt(Instant.now());
        }
        return workflowRepository.save(persistedFlow);
    }

    static void recordFlowChecksum(FlowVersion flow) {
        if ((flow.getChecksum() == null || flow.getChecksum().isBlank()) && flow.getFlowYaml() != null) {
            flow.setChecksum("sha256:" + ChecksumUtil.sha256(flow.getFlowYaml()));
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SkillVersion failSkillPublish(
            SkillVersion skill,
            PublicationRequest request,
            PublicationJob job,
            String error
    ) {
        SkillVersion persistedSkill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skill.getSkillId(), skill.getVersion())
                .orElse(skill);
        failJob(job, request, error);
        persistedSkill.setPublicationStatus(PublicationStatus.FAILED);
        persistedSkill.setLastPublishError(error);
        return skillRepository.save(persistedSkill);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SubagentVersion failSubagentPublish(
            SubagentVersion subagent,
            PublicationRequest request,
            PublicationJob job,
            String error
    ) {
        SubagentVersion persistedSubagent = subagentRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagent.getSubagentId(), subagent.getVersion())
                .orElse(subagent);
        failJob(job, request, error);
        persistedSubagent.setPublicationStatus(PublicationStatus.FAILED);
        persistedSubagent.setLastPublishError(error);
        return subagentRepository.save(persistedSubagent);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FlowVersion failFlowPublish(
            FlowVersion flow,
            PublicationRequest request,
            PublicationJob job,
            String error
    ) {
        FlowVersion persistedFlow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flow.getFlowId(), flow.getVersion())
                .orElse(flow);
        failJob(job, request, error);
        persistedFlow.setPublicationStatus(PublicationStatus.FAILED);
        persistedFlow.setLastPublishError(error);
        return workflowRepository.save(persistedFlow);
    }

    private PublicationJob startJob(
            PublicationEntityType type,
            String entityId,
            String version,
            PublicationRequest request
    ) {
        Instant now = Instant.now();
        int claimed = publicationRepository.transitionIfCurrent(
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

        int attempt = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).size() + 1;
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .entityType(type)
                .entityId(entityId)
                .version(version)
                .status(PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(attempt)
                .startedAt(now)
                .createdAt(now)
                .build();
        publicationRepository.saveJob(job);
        return job;
    }

    private void completeJob(
            PublicationJob job,
            PublicationRequest request,
            PublicationPipeline.PublishResult result
    ) {
        job.setStatus(PublicationJobStatus.COMPLETED);
        job.setStep("completed");
        job.setError(null);
        job.setCommitSha(result.commitSha());
        job.setPrUrl(result.prUrl());
        job.setPrNumber(result.prNumber());
        job.setFinishedAt(Instant.now());
        publicationRepository.saveJob(job);
        request.setStatus(result.awaitingMerge() ? PublicationStatus.PUBLISHING : PublicationStatus.PUBLISHED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);
    }

    private void failJob(PublicationJob job, PublicationRequest request, String error) {
        job.setStatus(PublicationJobStatus.FAILED);
        if (!PublicationPipeline.remoteMutationMayHaveStarted(job)) {
            job.setStep("failed");
        }
        job.setError(error);
        job.setFinishedAt(Instant.now());
        publicationRepository.saveJob(job);
        request.setStatus(PublicationStatus.FAILED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(error);
        publicationRepository.saveRequest(request);
    }

    private void requireApprover(User user) {
        if (user == null || !user.hasAnyRole(Role.FLOW_CONFIGURATOR, Role.ADMIN)) {
            throw new ValidationException("Approver role is required");
        }
    }
}
