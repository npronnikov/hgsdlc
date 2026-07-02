package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleApprovalStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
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
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class PublicationService implements PublicationCommandUseCase, PublicationQueryUseCase {

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final RuleRepository ruleRepository;
    private final WorkflowRepository workflowRepository;
    private final PublicationPipeline publicationPipeline;

    public PublicationService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            RuleRepository ruleRepository,
            WorkflowRepository workflowRepository,
            PublicationPipeline publicationPipeline
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.ruleRepository = ruleRepository;
        this.workflowRepository = workflowRepository;
        this.publicationPipeline = publicationPipeline;
    }

    // ── Direct publish (team scope, privileged user) ──────────────────────────

    @Transactional
    public FlowVersion directPublishFlow(FlowVersion flow, String actorId) {
        Instant now = Instant.now();
        PublicationJob job = buildDirectJob(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishFlow(flow, job);
            job.setStatus(PublicationJobStatus.COMPLETED);
            job.setStep("completed");
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            flow.setPublishedCommitSha(result.commitSha());
            flow.setPublishedPrUrl(result.prUrl());
            flow.setLastPublishError(null);
            flow.setSourceRef(result.sourceRef());
            flow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
            if (!result.awaitingMerge()) {
                flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                flow.setStatus(FlowStatus.PUBLISHED);
                flow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
                if (flow.getApprovedBy() == null) flow.setApprovedBy(actorId);
                if (flow.getApprovedAt() == null) flow.setApprovedAt(Instant.now());
                if (flow.getPublishedAt() == null) flow.setPublishedAt(Instant.now());
            }
            flow.setSavedAt(Instant.now());
            flow.setSavedBy(actorId);
            return workflowRepository.save(flow);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            job.setStatus(PublicationJobStatus.FAILED);
            job.setStep("failed");
            job.setError(error);
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            flow.setPublicationStatus(PublicationStatus.FAILED);
            flow.setLastPublishError(error);
            workflowRepository.save(flow);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    @Transactional
    public SkillVersion directPublishSkill(SkillVersion skill, String actorId) {
        Instant now = Instant.now();
        PublicationJob job = buildDirectJob(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishSkill(skill, job);
            job.setStatus(PublicationJobStatus.COMPLETED);
            job.setStep("completed");
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            skill.setPublishedCommitSha(result.commitSha());
            skill.setPublishedPrUrl(result.prUrl());
            skill.setLastPublishError(null);
            skill.setSourceRef(result.sourceRef());
            skill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
            if (!result.awaitingMerge()) {
                skill.setPublicationStatus(PublicationStatus.PUBLISHED);
                skill.setStatus(SkillStatus.PUBLISHED);
                skill.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
                if (skill.getApprovedBy() == null) skill.setApprovedBy(actorId);
                if (skill.getApprovedAt() == null) skill.setApprovedAt(Instant.now());
                if (skill.getPublishedAt() == null) skill.setPublishedAt(Instant.now());
            }
            skill.setSavedAt(Instant.now());
            skill.setSavedBy(actorId);
            return skillRepository.save(skill);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            job.setStatus(PublicationJobStatus.FAILED);
            job.setStep("failed");
            job.setError(error);
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            skill.setPublicationStatus(PublicationStatus.FAILED);
            skill.setLastPublishError(error);
            skillRepository.save(skill);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    @Transactional
    public RuleVersion directPublishRule(RuleVersion rule, String actorId) {
        Instant now = Instant.now();
        PublicationJob job = buildDirectJob(PublicationEntityType.RULE, rule.getRuleId(), rule.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishRule(rule, job);
            job.setStatus(PublicationJobStatus.COMPLETED);
            job.setStep("completed");
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            rule.setPublishedCommitSha(result.commitSha());
            rule.setPublishedPrUrl(result.prUrl());
            rule.setLastPublishError(null);
            rule.setSourceRef(result.sourceRef());
            rule.setSourcePath("rules/" + rule.getRuleId() + "/" + rule.getVersion());
            if (!result.awaitingMerge()) {
                rule.setPublicationStatus(PublicationStatus.PUBLISHED);
                rule.setStatus(RuleStatus.PUBLISHED);
                rule.setApprovalStatus(RuleApprovalStatus.PUBLISHED);
                if (rule.getApprovedBy() == null) rule.setApprovedBy(actorId);
                if (rule.getApprovedAt() == null) rule.setApprovedAt(Instant.now());
                if (rule.getPublishedAt() == null) rule.setPublishedAt(Instant.now());
            }
            rule.setSavedAt(Instant.now());
            rule.setSavedBy(actorId);
            return ruleRepository.save(rule);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            job.setStatus(PublicationJobStatus.FAILED);
            job.setStep("failed");
            job.setError(error);
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            rule.setPublicationStatus(PublicationStatus.FAILED);
            rule.setLastPublishError(error);
            ruleRepository.save(rule);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    // ── Upsert requests ──────────────────────────────────────────────────────

    @Transactional
    public void upsertSkillRequest(SkillVersion skill, String actorId) {
        upsertRequest(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(),
                skill.getCanonicalName(), actorId);
    }

    @Transactional
    public void upsertRuleRequest(RuleVersion rule, String actorId) {
        upsertRequest(PublicationEntityType.RULE, rule.getRuleId(), rule.getVersion(),
                rule.getCanonicalName(), actorId);
    }

    @Transactional
    public void upsertFlowRequest(FlowVersion flow, String actorId) {
        upsertRequest(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(),
                flow.getCanonicalName(), actorId);
    }

    // ── Approve ──────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public SkillVersion approveSkillPublication(String skillId, String version, User approver) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));
        String approverId = approveRequest(request, approver);
        return runPublishJob(skill, request, approverId);
    }

    @Override
    @Transactional
    public RuleVersion approveRulePublication(String ruleId, String version, User approver) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, ruleId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for rule: " + ruleId + "@" + version));
        RuleVersion rule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));
        String approverId = approveRequest(request, approver);
        return runPublishJob(rule, request, approverId);
    }

    @Override
    @Transactional
    public FlowVersion approveFlowPublication(String flowId, String version, User approver) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        String approverId = approveRequest(request, approver);
        return runPublishJob(flow, request, approverId);
    }

    // ── Reject ───────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));
        rejectRequest(request, approver, reason);
        skill.setPublicationStatus(PublicationStatus.REJECTED);
        skill.setLastPublishError(reason);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(approver.getUsername());
        return skillRepository.save(skill);
    }

    @Override
    @Transactional
    public RuleVersion rejectRulePublication(String ruleId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, ruleId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for rule: " + ruleId + "@" + version));
        RuleVersion rule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));
        rejectRequest(request, approver, reason);
        rule.setPublicationStatus(PublicationStatus.REJECTED);
        rule.setLastPublishError(reason);
        rule.setSavedAt(Instant.now());
        rule.setSavedBy(approver.getUsername());
        return ruleRepository.save(rule);
    }

    @Override
    @Transactional
    public FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        rejectRequest(request, approver, reason);
        flow.setPublicationStatus(PublicationStatus.REJECTED);
        flow.setLastPublishError(reason);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(approver.getUsername());
        return workflowRepository.save(flow);
    }

    // ── Retry ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public SkillVersion retrySkillPublication(String skillId, String version, User user) {
        requireApprover(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));
        retryRequest(request);
        return runPublishJob(skill, request, user.getUsername());
    }

    @Override
    @Transactional
    public RuleVersion retryRulePublication(String ruleId, String version, User user) {
        requireApprover(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.RULE, ruleId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for rule: " + ruleId + "@" + version));
        RuleVersion rule = ruleRepository
                .findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));
        retryRequest(request);
        return runPublishJob(rule, request, user.getUsername());
    }

    @Override
    @Transactional
    public FlowVersion retryFlowPublication(String flowId, String version, User user) {
        requireApprover(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        retryRequest(request);
        return runPublishJob(flow, request, user.getUsername());
    }

    // ── Queries ──────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public List<PublicationRequest> listRequests(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllRequestsByOrderByCreatedAtDesc();
        }
        PublicationStatus status = PublicationStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationJob> listJobs(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllJobsByOrderByCreatedAtDesc();
        }
        PublicationJobStatus status = PublicationJobStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findJobsByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationJob> jobsByRequest(UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId);
    }

    // ── RunPublishJob per entity type ─────────────────────────────────────────

    private SkillVersion runPublishJob(SkillVersion skill, PublicationRequest request, String actor) {
        skill.setPublicationStatus(PublicationStatus.PUBLISHING);
        skill.setLastPublishError(null);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(actor);
        skillRepository.save(skill);

        PublicationJob job = startJob(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(), request.getId());
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishSkill(skill, job);
            completeJob(job, request, result);
            skill.setPublishedCommitSha(result.commitSha());
            skill.setPublishedPrUrl(result.prUrl());
            skill.setLastPublishError(null);
            skill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
            skill.setSourceRef(result.sourceRef());
            if (!result.awaitingMerge()) {
                skill.setPublicationStatus(PublicationStatus.PUBLISHED);
                skill.setStatus(SkillStatus.PUBLISHED);
                skill.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
                if (skill.getApprovedAt() == null) skill.setApprovedAt(Instant.now());
                if (skill.getPublishedAt() == null) skill.setPublishedAt(Instant.now());
            }
            return skillRepository.save(skill);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            failJob(job, request, error);
            skill.setPublicationStatus(PublicationStatus.FAILED);
            skill.setLastPublishError(error);
            skillRepository.save(skill);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private RuleVersion runPublishJob(RuleVersion rule, PublicationRequest request, String actor) {
        rule.setPublicationStatus(PublicationStatus.PUBLISHING);
        rule.setLastPublishError(null);
        rule.setSavedAt(Instant.now());
        rule.setSavedBy(actor);
        ruleRepository.save(rule);

        PublicationJob job = startJob(PublicationEntityType.RULE, rule.getRuleId(), rule.getVersion(), request.getId());
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishRule(rule, job);
            completeJob(job, request, result);
            rule.setPublishedCommitSha(result.commitSha());
            rule.setPublishedPrUrl(result.prUrl());
            rule.setLastPublishError(null);
            rule.setSourcePath("rules/" + rule.getRuleId() + "/" + rule.getVersion());
            rule.setSourceRef(result.sourceRef());
            if (!result.awaitingMerge()) {
                rule.setPublicationStatus(PublicationStatus.PUBLISHED);
                rule.setStatus(RuleStatus.PUBLISHED);
                rule.setApprovalStatus(RuleApprovalStatus.PUBLISHED);
                if (rule.getApprovedAt() == null) rule.setApprovedAt(Instant.now());
                if (rule.getPublishedAt() == null) rule.setPublishedAt(Instant.now());
            }
            return ruleRepository.save(rule);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            failJob(job, request, error);
            rule.setPublicationStatus(PublicationStatus.FAILED);
            rule.setLastPublishError(error);
            ruleRepository.save(rule);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private FlowVersion runPublishJob(FlowVersion flow, PublicationRequest request, String actor) {
        flow.setPublicationStatus(PublicationStatus.PUBLISHING);
        flow.setLastPublishError(null);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(actor);
        workflowRepository.save(flow);

        PublicationJob job = startJob(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(), request.getId());
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishFlow(flow, job);
            completeJob(job, request, result);
            flow.setPublishedCommitSha(result.commitSha());
            flow.setPublishedPrUrl(result.prUrl());
            flow.setLastPublishError(null);
            flow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
            flow.setSourceRef(result.sourceRef());
            if (!result.awaitingMerge()) {
                flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                flow.setStatus(FlowStatus.PUBLISHED);
                flow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
                if (flow.getApprovedAt() == null) flow.setApprovedAt(Instant.now());
                if (flow.getPublishedAt() == null) flow.setPublishedAt(Instant.now());
            }
            return workflowRepository.save(flow);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            failJob(job, request, error);
            flow.setPublicationStatus(PublicationStatus.FAILED);
            flow.setLastPublishError(error);
            workflowRepository.save(flow);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    // ── Shared helpers ────────────────────────────────────────────────────────

    private void upsertRequest(PublicationEntityType type, String entityId, String version,
                               String canonicalName, String actorId) {
        Instant now = Instant.now();
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(type, entityId, version)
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

    private String approveRequest(PublicationRequest request, User approver) {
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

    private void rejectRequest(PublicationRequest request, User approver, String reason) {
        Instant now = Instant.now();
        request.setStatus(PublicationStatus.REJECTED);
        request.setUpdatedAt(now);
        request.setLastError(reason);
        publicationRepository.saveRequest(request);
        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(approver.getUsername())
                .decision(PublicationDecision.REJECT)
                .comment(reason)
                .createdAt(now)
                .build());
    }

    private void retryRequest(PublicationRequest request) {
        if (request.getStatus() != PublicationStatus.FAILED && request.getStatus() != PublicationStatus.APPROVED) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);
    }

    private PublicationJob buildDirectJob(PublicationEntityType type, String entityId, String version, Instant now) {
        return PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(null)
                .entityType(type)
                .entityId(entityId)
                .version(version)
                .status(PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(1)
                .startedAt(now)
                .createdAt(now)
                .build();
    }

    private PublicationJob startJob(PublicationEntityType type, String entityId, String version, UUID requestId) {
        Instant now = Instant.now();
        int attempt = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId).size() + 1;
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(requestId)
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

    private void completeJob(PublicationJob job, PublicationRequest request, PublicationPipeline.PublishResult result) {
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

    private String errorMessage(Exception ex) {
        return ex.getMessage() == null ? ex.toString() : ex.getMessage();
    }

    public record PublicationDashboard(
            List<PublicationRequest> requests,
            List<PublicationJob> jobs
    ) {
    }
}
