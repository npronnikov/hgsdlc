package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleApprovalStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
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
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.UUID;

@Service
public class PublicationTxService {

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository subagentRepository;
    private final RuleRepository ruleRepository;
    private final WorkflowRepository workflowRepository;

    public PublicationTxService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository subagentRepository,
            RuleRepository ruleRepository,
            WorkflowRepository workflowRepository
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.ruleRepository = ruleRepository;
        this.workflowRepository = workflowRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String approveRequest(PublicationRequest request, User approver) {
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
        return approverId;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void retryRequest(PublicationRequest request) {
        if (request.getStatus() != PublicationStatus.FAILED && request.getStatus() != PublicationStatus.APPROVED) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startSkillPublish(SkillVersion skill, PublicationRequest request, String actor) {
        skill.setPublicationStatus(PublicationStatus.PUBLISHING);
        skill.setLastPublishError(null);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(actor);
        skillRepository.save(skill);
        return startJob(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startSubagentPublish(SubagentVersion subagent, PublicationRequest request, String actor) {
        subagent.setPublicationStatus(PublicationStatus.PUBLISHING);
        subagent.setLastPublishError(null);
        subagent.setSavedAt(Instant.now());
        subagent.setSavedBy(actor);
        subagentRepository.save(subagent);
        return startJob(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startRulePublish(RuleVersion rule, PublicationRequest request, String actor) {
        rule.setPublicationStatus(PublicationStatus.PUBLISHING);
        rule.setLastPublishError(null);
        rule.setSavedAt(Instant.now());
        rule.setSavedBy(actor);
        ruleRepository.save(rule);
        return startJob(PublicationEntityType.RULE, rule.getRuleId(), rule.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PublicationJob startFlowPublish(FlowVersion flow, PublicationRequest request, String actor) {
        flow.setPublicationStatus(PublicationStatus.PUBLISHING);
        flow.setLastPublishError(null);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(actor);
        workflowRepository.save(flow);
        return startJob(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(), request);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SkillVersion completeSkillPublish(
            SkillVersion skill,
            PublicationRequest request,
            PublicationJob job,
            PublicationPipeline.PublishResult result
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
        if (!result.awaitingMerge()) {
            persistedSkill.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedSkill.setStatus(SkillStatus.PUBLISHED);
            persistedSkill.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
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
            PublicationPipeline.PublishResult result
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
        if (!result.awaitingMerge()) {
            persistedSubagent.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedSubagent.setStatus(SubagentStatus.PUBLISHED);
            persistedSubagent.setApprovalStatus(SubagentApprovalStatus.PUBLISHED);
            if (persistedSubagent.getApprovedAt() == null) persistedSubagent.setApprovedAt(Instant.now());
            if (persistedSubagent.getPublishedAt() == null) persistedSubagent.setPublishedAt(Instant.now());
        }
        return subagentRepository.save(persistedSubagent);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RuleVersion completeRulePublish(
            RuleVersion rule,
            PublicationRequest request,
            PublicationJob job,
            PublicationPipeline.PublishResult result
    ) {
        RuleVersion persistedRule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(rule.getRuleId(), rule.getVersion())
                .orElse(rule);
        completeJob(job, request, result);
        persistedRule.setPublishedCommitSha(result.commitSha());
        persistedRule.setPublishedPrUrl(result.prUrl());
        persistedRule.setLastPublishError(null);
        persistedRule.setSourcePath("rules/" + rule.getRuleId() + "/" + rule.getVersion());
        persistedRule.setSourceRef(result.sourceRef());
        if (!result.awaitingMerge()) {
            persistedRule.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedRule.setStatus(RuleStatus.PUBLISHED);
            persistedRule.setApprovalStatus(RuleApprovalStatus.PUBLISHED);
            if (persistedRule.getApprovedAt() == null) persistedRule.setApprovedAt(Instant.now());
            if (persistedRule.getPublishedAt() == null) persistedRule.setPublishedAt(Instant.now());
        }
        return ruleRepository.save(persistedRule);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FlowVersion completeFlowPublish(
            FlowVersion flow,
            PublicationRequest request,
            PublicationJob job,
            PublicationPipeline.PublishResult result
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
        if (!result.awaitingMerge()) {
            persistedFlow.setPublicationStatus(PublicationStatus.PUBLISHED);
            persistedFlow.setStatus(FlowStatus.PUBLISHED);
            persistedFlow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
            if (persistedFlow.getApprovedAt() == null) persistedFlow.setApprovedAt(Instant.now());
            if (persistedFlow.getPublishedAt() == null) persistedFlow.setPublishedAt(Instant.now());
        }
        return workflowRepository.save(persistedFlow);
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
    public RuleVersion failRulePublish(
            RuleVersion rule,
            PublicationRequest request,
            PublicationJob job,
            String error
    ) {
        RuleVersion persistedRule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(rule.getRuleId(), rule.getVersion())
                .orElse(rule);
        failJob(job, request, error);
        persistedRule.setPublicationStatus(PublicationStatus.FAILED);
        persistedRule.setLastPublishError(error);
        return ruleRepository.save(persistedRule);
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
        request.setStatus(PublicationStatus.PUBLISHING);
        request.setUpdatedAt(now);
        request.setLastError(null);
        publicationRepository.saveRequest(request);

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
        job.setStep("failed");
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
