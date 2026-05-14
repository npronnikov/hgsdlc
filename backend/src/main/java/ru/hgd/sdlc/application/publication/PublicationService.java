package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.publication.*;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

@Service
public class PublicationService implements PublicationCommandUseCase, PublicationQueryUseCase {
    private static final String TEAM_SCOPE = "team";
    private static final String DB_SOURCE_REF = "db";

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final RuleRepository ruleRepository;
    private final WorkflowRepository workflowRepository;
    private final SettingsRepository systemSettingRepository;
    private final CatalogYamlWriter catalogYamlWriter;
    private final CatalogGitClient catalogGitClient;
    private final ScmApiClient scmApiClient;

    public PublicationService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            RuleRepository ruleRepository,
            WorkflowRepository workflowRepository,
            SettingsRepository systemSettingRepository,
            CatalogYamlWriter catalogYamlWriter,
            CatalogGitClient catalogGitClient,
            ScmApiClient scmApiClient
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.ruleRepository = ruleRepository;
        this.workflowRepository = workflowRepository;
        this.systemSettingRepository = systemSettingRepository;
        this.catalogYamlWriter = catalogYamlWriter;
        this.catalogGitClient = catalogGitClient;
        this.scmApiClient = scmApiClient;
    }

    @Transactional
    public void upsertSkillRequest(SkillVersion skill, String actorId) {
        Instant now = Instant.now();
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion())
                .orElseGet(() -> PublicationRequest.builder()
                        .id(UUID.randomUUID())
                        .entityType(PublicationEntityType.SKILL)
                        .entityId(skill.getSkillId())
                        .version(skill.getVersion())
                        .canonicalName(skill.getCanonicalName())
                        .author(actorId)
                        .approvalCount(0)
                        .requiredApprovals(1)
                        .createdAt(now)
                        .build());
        request.setCanonicalName(skill.getCanonicalName());
        request.setStatus(PublicationStatus.PENDING_APPROVAL);
        request.setLastError(null);
        request.setUpdatedAt(now);
        publicationRepository.saveRequest(request);
    }

    @Transactional
    public void upsertRuleRequest(RuleVersion rule, String actorId) {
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
    public void upsertFlowRequest(FlowVersion flow, String actorId) {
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
    public SkillVersion approveSkillPublication(String skillId, String version, User approver) {
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));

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

        return runPublishJob(skill, request, approverId);
    }

    @Transactional
    public SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));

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

        skill.setPublicationStatus(PublicationStatus.REJECTED);
        skill.setLastPublishError(reason);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(approver.getUsername());
        return skillRepository.save(skill);
    }

    @Transactional
    public SkillVersion retrySkillPublication(String skillId, String version, User user) {
        requireApprover(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SKILL, skillId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for skill: " + skillId + "@" + version));
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));

        if (request.getStatus() != PublicationStatus.FAILED && request.getStatus() != PublicationStatus.APPROVED) {
            throw new ValidationException("Retry is allowed only for failed or approved requests");
        }
        request.setStatus(PublicationStatus.APPROVED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);
        return runPublishJob(skill, request, user.getUsername());
    }

    @Transactional
    public RuleVersion approveRulePublication(String ruleId, String version, User approver) {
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

        return runPublishRuleJob(rule, request, approverId);
    }

    @Transactional
    public RuleVersion rejectRulePublication(String ruleId, String version, User approver, String reason) {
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
    public RuleVersion retryRulePublication(String ruleId, String version, User user) {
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
        return runPublishRuleJob(rule, request, user.getUsername());
    }

    @Transactional
    public FlowVersion approveFlowPublication(String flowId, String version, User approver) {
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

        return runPublishFlowJob(flow, request, approverId);
    }

    @Transactional
    public FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason) {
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
    public FlowVersion retryFlowPublication(String flowId, String version, User user) {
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
        return runPublishFlowJob(flow, request, user.getUsername());
    }

    @Transactional(readOnly = true)
    public List<PublicationRequest> listRequests(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllRequestsByOrderByCreatedAtDesc();
        }
        PublicationStatus status = PublicationStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(status);
    }

    @Transactional(readOnly = true)
    public List<PublicationJob> listJobs(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllJobsByOrderByCreatedAtDesc();
        }
        PublicationJobStatus status = PublicationJobStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findJobsByStatusOrderByCreatedAtDesc(status);
    }

    @Transactional(readOnly = true)
    public List<PublicationJob> jobsByRequest(UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId);
    }

    private SkillVersion runPublishJob(SkillVersion skill, PublicationRequest request, String actor) {
        Instant now = Instant.now();
        int attempt = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).size() + 1;
        PublicationJob job = PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .entityType(PublicationEntityType.SKILL)
                .entityId(skill.getSkillId())
                .version(skill.getVersion())
                .status(PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(attempt)
                .startedAt(now)
                .createdAt(now)
                .build();
        publicationRepository.saveJob(job);

        skill.setPublicationStatus(PublicationStatus.PUBLISHING);
        skill.setLastPublishError(null);
        skill.setSavedAt(now);
        skill.setSavedBy(actor);
        skillRepository.save(skill);

        try {
            PublishResult publishResult = publish(skill, request, job);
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

            skill.setPublishedCommitSha(publishResult.commitSha());
            skill.setPublishedPrUrl(publishResult.prUrl());
            skill.setLastPublishError(null);
            skill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
            skill.setSourceRef(publishResult.sourceRef());
            if (!publishResult.awaitingMerge()) {
                skill.setPublicationStatus(PublicationStatus.PUBLISHED);
                skill.setStatus(ru.hgd.sdlc.domain.catalog.skill.SkillStatus.PUBLISHED);
                skill.setApprovalStatus(ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus.PUBLISHED);
                if (skill.getApprovedAt() == null) {
                    skill.setApprovedAt(Instant.now());
                }
                if (skill.getPublishedAt() == null) {
                    skill.setPublishedAt(Instant.now());
                }
            }
            return skillRepository.save(skill);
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

            skill.setPublicationStatus(PublicationStatus.FAILED);
            skill.setLastPublishError(error);
            skillRepository.save(skill);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private RuleVersion runPublishRuleJob(RuleVersion rule, PublicationRequest request, String actor) {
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
            PublishResult publishResult = publishRule(rule, request, job);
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
                rule.setStatus(ru.hgd.sdlc.domain.catalog.rule.RuleStatus.PUBLISHED);
                rule.setApprovalStatus(ru.hgd.sdlc.domain.catalog.rule.RuleApprovalStatus.PUBLISHED);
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

    private FlowVersion runPublishFlowJob(FlowVersion flow, PublicationRequest request, String actor) {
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
            PublishResult publishResult = publishFlow(flow, request, job);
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

    private PublishResult publish(SkillVersion skill, PublicationRequest request, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(skill.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }

        CatalogGitSettings settings = loadCatalogGitSettings();
        String sourceDir = "skills/" + skill.getSkillId() + "/" + skill.getVersion();

        Path repoPath = CatalogGitClient.resolveCatalogRepoPath(settings.workspaceRoot(), settings.repoUrl());
        catalogGitClient.syncMirror(settings.repoUrl(), settings.defaultBranch(), repoPath);

        String branchName = "publish/skill/" + skill.getSkillId() + "/" + skill.getVersion().replace('.', '-') + "/" + Instant.now().toEpochMilli();
        job.setStep("git_prepare");
        job.setBranchName(branchName);
        publicationRepository.saveJob(job);

        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "checkout", "-B", branchName, "origin/" + settings.defaultBranch()));
        catalogGitClient.configureGitIdentity(repoPath);
        catalogYamlWriter.writeSkillFiles(repoPath, sourceDir, skill, settings.defaultBranch());

        job.setStep("git_commit");
        publicationRepository.saveJob(job);
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "add", sourceDir));
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "commit", "-m", "publish(skill): " + skill.getCanonicalName()));
        String commitSha = catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "rev-parse", "HEAD")).trim();

        catalogGitClient.pushBranch(repoPath, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), branchName);

        job.setStep("create_pr");
        publicationRepository.saveJob(job);
        ScmApiClient.PrResult prResult = scmApiClient.createPullRequest(
                settings.repoUrl(), settings.defaultBranch(), settings.scmProvider(),
                settings.scmApiBaseUrl(), settings.scmApiToken(), branchName, skill.getCanonicalName());
        catalogGitClient.checkoutOrCreateBranch(repoPath, settings.defaultBranch());
        return new PublishResult(commitSha, prResult.url(), prResult.number(), branchName, true);
    }

    private PublishResult publishRule(RuleVersion rule, PublicationRequest request, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(rule.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }

        CatalogGitSettings settings = loadCatalogGitSettings();
        String sourceDir = "rules/" + rule.getRuleId() + "/" + rule.getVersion();

        Path repoPath = CatalogGitClient.resolveCatalogRepoPath(settings.workspaceRoot(), settings.repoUrl());
        catalogGitClient.syncMirror(settings.repoUrl(), settings.defaultBranch(), repoPath);

        String branchName = "publish/rule/" + rule.getRuleId() + "/" + rule.getVersion().replace('.', '-') + "/" + Instant.now().toEpochMilli();
        job.setStep("git_prepare");
        job.setBranchName(branchName);
        publicationRepository.saveJob(job);

        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "checkout", "-B", branchName, "origin/" + settings.defaultBranch()));
        catalogGitClient.configureGitIdentity(repoPath);
        catalogYamlWriter.writeRuleFiles(repoPath, sourceDir, rule, settings.defaultBranch());

        job.setStep("git_commit");
        publicationRepository.saveJob(job);
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "add", sourceDir));
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "commit", "-m", "publish(rule): " + rule.getCanonicalName()));
        String commitSha = catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "rev-parse", "HEAD")).trim();
        catalogGitClient.pushBranch(repoPath, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), branchName);

        job.setStep("create_pr");
        publicationRepository.saveJob(job);
        ScmApiClient.PrResult prResult = scmApiClient.createPullRequest(
                settings.repoUrl(), settings.defaultBranch(), settings.scmProvider(),
                settings.scmApiBaseUrl(), settings.scmApiToken(), branchName, rule.getCanonicalName());
        catalogGitClient.checkoutOrCreateBranch(repoPath, settings.defaultBranch());
        return new PublishResult(commitSha, prResult.url(), prResult.number(), branchName, true);
    }

    private PublishResult publishFlow(FlowVersion flow, PublicationRequest request, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(flow.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }

        CatalogGitSettings settings = loadCatalogGitSettings();
        String sourceDir = "flows/" + flow.getFlowId() + "/" + flow.getVersion();

        Path repoPath = CatalogGitClient.resolveCatalogRepoPath(settings.workspaceRoot(), settings.repoUrl());
        catalogGitClient.syncMirror(settings.repoUrl(), settings.defaultBranch(), repoPath);

        String branchName = "publish/flow/" + flow.getFlowId() + "/" + flow.getVersion().replace('.', '-') + "/" + Instant.now().toEpochMilli();
        job.setStep("git_prepare");
        job.setBranchName(branchName);
        publicationRepository.saveJob(job);

        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "checkout", "-B", branchName, "origin/" + settings.defaultBranch()));
        catalogGitClient.configureGitIdentity(repoPath);
        catalogYamlWriter.writeFlowFiles(repoPath, sourceDir, flow, settings.defaultBranch());

        job.setStep("git_commit");
        publicationRepository.saveJob(job);
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "add", sourceDir));
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "commit", "-m", "publish(flow): " + flow.getCanonicalName()));
        String commitSha = catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "rev-parse", "HEAD")).trim();
        catalogGitClient.pushBranch(repoPath, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), branchName);

        job.setStep("create_pr");
        publicationRepository.saveJob(job);
        ScmApiClient.PrResult prResult = scmApiClient.createPullRequest(
                settings.repoUrl(), settings.defaultBranch(), settings.scmProvider(),
                settings.scmApiBaseUrl(), settings.scmApiToken(), branchName, flow.getCanonicalName());
        catalogGitClient.checkoutOrCreateBranch(repoPath, settings.defaultBranch());
        return new PublishResult(commitSha, prResult.url(), prResult.number(), branchName, true);
    }

    private CatalogGitSettings loadCatalogGitSettings() {
        String repoUrl = valueOrDefault(SettingsService.CATALOG_REPO_URL_KEY, "");
        String branch = valueOrDefault(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, "");
        String username = valueOrDefault(SettingsService.CATALOG_GIT_USERNAME_KEY, "");
        String rawProvider = valueOrDefault(SettingsService.CATALOG_SCM_PROVIDER_KEY, ScmApiClient.SCM_PROVIDER_GITHUB);
        String scmProvider = rawProvider.trim().toLowerCase(Locale.ROOT);
        if (!ScmApiClient.SCM_PROVIDER_GITHUB.equals(scmProvider) && !ScmApiClient.SCM_PROVIDER_GITEA.equals(scmProvider)) {
            throw new ValidationException("scm_provider must be github or gitea");
        }
        String rawApiBaseUrl = valueOrDefault(SettingsService.CATALOG_SCM_API_BASE_URL_KEY,
                ScmApiClient.SCM_PROVIDER_GITHUB.equals(scmProvider) ? ScmApiClient.DEFAULT_GITHUB_API_BASE_URL : "");
        String scmApiBaseUrl;
        if (rawApiBaseUrl == null || rawApiBaseUrl.isBlank()) {
            scmApiBaseUrl = ScmApiClient.SCM_PROVIDER_GITHUB.equals(scmProvider) ? ScmApiClient.DEFAULT_GITHUB_API_BASE_URL : "";
        } else {
            String normalized = rawApiBaseUrl.trim();
            if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
                throw new ValidationException("scm_api_base_url must start with http:// or https://");
            }
            scmApiBaseUrl = normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
        }
        String scmApiToken = valueOrDefault(SettingsService.CATALOG_SCM_API_TOKEN_KEY, "");
        String workspaceRoot = valueOrDefault(SettingsService.WORKSPACE_ROOT_KEY, "/tmp/workspace");
        if (repoUrl.isBlank()) {
            throw new ValidationException("catalog_repo_url is required");
        }
        if (branch.isBlank()) {
            throw new ValidationException("catalog_default_branch is required");
        }
        return new CatalogGitSettings(repoUrl, branch, username, scmProvider, scmApiBaseUrl, scmApiToken, workspaceRoot);
    }

    private String valueOrDefault(String key, String fallback) {
        Optional<SystemSetting> setting = systemSettingRepository.findById(key);
        String value = setting.map(SystemSetting::getSettingValue).orElse(null);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    private boolean isTeamScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return false;
        }
        return TEAM_SCOPE.equals(scope.trim().toLowerCase(Locale.ROOT));
    }

    private void requireApprover(User user) {
        if (user == null || !user.hasAnyRole(Role.TECH_APPROVER, Role.ADMIN)) {
            throw new ValidationException("Approver role is required");
        }
    }

    public record PublicationDashboard(
            List<PublicationRequest> requests,
            List<PublicationJob> jobs
    ) {}

    private record CatalogGitSettings(
            String repoUrl,
            String defaultBranch,
            String gitUsername,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String workspaceRoot
    ) {}

    private record PublishResult(String commitSha, String prUrl, Integer prNumber, String sourceRef, boolean awaitingMerge) {}
}
