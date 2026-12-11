package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.publication.command.CatalogPublicationCommand;
import ru.hgd.sdlc.application.publication.command.CatalogPublicationCommand.Action;
import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationOwner;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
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
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

@Service
public class PublicationService implements PublicationCommandUseCase, PublicationQueryUseCase {

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final WorkflowRepository workflowRepository;
    private final FlowYamlParser flowYamlParser;
    private final McpFlowReferenceValidator mcpFlowReferenceValidator;
    private final PublicationPipeline publicationPipeline;
    private final PublicationTxService publicationTxService;
    private final Optional<CatalogPublicationOwner> publicationOwner;

    public PublicationService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            WorkflowRepository workflowRepository,
            FlowYamlParser flowYamlParser,
            McpFlowReferenceValidator mcpFlowReferenceValidator,
            PublicationPipeline publicationPipeline,
            PublicationTxService publicationTxService,
            Optional<CatalogPublicationOwner> publicationOwner
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.workflowRepository = workflowRepository;
        this.flowYamlParser = flowYamlParser;
        this.mcpFlowReferenceValidator = mcpFlowReferenceValidator;
        this.publicationPipeline = publicationPipeline;
        this.publicationTxService = publicationTxService;
        this.publicationOwner = publicationOwner;
    }

    // ── Direct publish (team scope, privileged user) ──────────────────────────

    @Transactional
    public FlowVersion directPublishFlow(FlowVersion flow, String actorId) {
        validateFlowMcpReferences(flow);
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
                PublicationTxService.recordFlowChecksum(flow);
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
    public SubagentVersion directPublishSubagent(SubagentVersion subagent, String actorId) {
        Instant now = Instant.now();
        PublicationJob job = buildDirectJob(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishSubagent(subagent, job);
            job.setStatus(PublicationJobStatus.COMPLETED);
            job.setStep("completed");
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            subagent.setPublishedCommitSha(result.commitSha());
            subagent.setPublishedPrUrl(result.prUrl());
            subagent.setLastPublishError(null);
            subagent.setSourceRef(result.sourceRef());
            subagent.setSourcePath("subagents/" + subagent.getSubagentId() + "/" + subagent.getVersion());
            if (!result.awaitingMerge()) {
                subagent.setPublicationStatus(PublicationStatus.PUBLISHED);
                subagent.setStatus(SubagentStatus.PUBLISHED);
                subagent.setApprovalStatus(SubagentApprovalStatus.PUBLISHED);
                if (subagent.getApprovedBy() == null) subagent.setApprovedBy(actorId);
                if (subagent.getApprovedAt() == null) subagent.setApprovedAt(Instant.now());
                if (subagent.getPublishedAt() == null) subagent.setPublishedAt(Instant.now());
            }
            subagent.setSavedAt(Instant.now());
            subagent.setSavedBy(actorId);
            return subagentRepository.save(subagent);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            job.setStatus(PublicationJobStatus.FAILED);
            job.setStep("failed");
            job.setError(error);
            job.setFinishedAt(Instant.now());
            publicationRepository.saveJob(job);
            subagent.setPublicationStatus(PublicationStatus.FAILED);
            subagent.setLastPublishError(error);
            subagentRepository.save(subagent);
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
    public void upsertSubagentRequest(SubagentVersion subagent, String actorId) {
        upsertRequest(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion(),
                subagent.getCanonicalName(), actorId);
    }

    @Transactional
    public void upsertFlowRequest(FlowVersion flow, String actorId) {
        upsertRequest(PublicationEntityType.FLOW, flow.getFlowId(), flow.getVersion(),
                flow.getCanonicalName(), actorId);
    }

    @Transactional
    public void requireEditableDraft(PublicationEntityType type, String entityId, String version) {
        publicationRepository.lockRequest(type, entityId, version).ifPresent(request -> {
            publicationTxService.requirePrResolved(request.getId());
            if (request.getStatus() == PublicationStatus.PENDING_APPROVAL
                    || request.getStatus() == PublicationStatus.APPROVED
                    || request.getStatus() == PublicationStatus.PUBLISHING
                    || request.getStatus() == PublicationStatus.PUBLISHED) {
                throw new ConflictException("The publication request changed while editing the draft");
            }
        });
    }

    // ── Approve ──────────────────────────────────────────────────────────────

    @Override
    public SkillVersion approveSkillPublication(String skillId, String version, User approver) {
        return publishSkill(skillId, version, approver, Action.APPROVE, null);
    }

    @Override
    public SubagentVersion approveSubagentPublication(String subagentId, String version, User approver) {
        return publishSubagent(subagentId, version, approver, Action.APPROVE, null);
    }

    @Override
    public FlowVersion approveFlowPublication(String flowId, String version, User approver) {
        return publishFlow(flowId, version, approver, Action.APPROVE, null);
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
    public SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason) {
        requireApprover(approver);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.SUBAGENT, subagentId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for subagent: " + subagentId + "@" + version));
        SubagentVersion subagent = subagentRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagentId, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + subagentId + "@" + version));
        rejectRequest(request, approver, reason);
        subagent.setPublicationStatus(PublicationStatus.REJECTED);
        subagent.setLastPublishError(reason);
        subagent.setSavedAt(Instant.now());
        subagent.setSavedBy(approver.getUsername());
        return subagentRepository.save(subagent);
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

    // ── Withdraw (автор отзывает собственную заявку) ──────────────────────────

    @Override
    @Transactional
    public SkillVersion withdrawSkillPublication(String skillId, String version, User user) {
        PublicationRequest request = requireWithdrawableRequest(
                PublicationEntityType.SKILL, skillId, version, "skill", user);
        SkillVersion skill = skillRepository
                .findFirstBySkillIdAndVersionOrderBySavedAtDesc(skillId, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + skillId + "@" + version));
        withdrawRequest(request, user);
        skill.setStatus(SkillStatus.DRAFT);
        skill.setApprovalStatus(SkillApprovalStatus.DRAFT);
        skill.setPublicationStatus(PublicationStatus.DRAFT);
        skill.setLastPublishError(null);
        skill.setSavedAt(Instant.now());
        skill.setSavedBy(user.getUsername());
        return skillRepository.save(skill);
    }

    @Override
    @Transactional
    public SubagentVersion withdrawSubagentPublication(String subagentId, String version, User user) {
        PublicationRequest request = requireWithdrawableRequest(
                PublicationEntityType.SUBAGENT, subagentId, version, "subagent", user);
        SubagentVersion subagent = subagentRepository
                .findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagentId, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + subagentId + "@" + version));
        withdrawRequest(request, user);
        subagent.setStatus(SubagentStatus.DRAFT);
        subagent.setApprovalStatus(SubagentApprovalStatus.DRAFT);
        subagent.setPublicationStatus(PublicationStatus.DRAFT);
        subagent.setLastPublishError(null);
        subagent.setSavedAt(Instant.now());
        subagent.setSavedBy(user.getUsername());
        return subagentRepository.save(subagent);
    }

    @Override
    @Transactional
    public FlowVersion withdrawFlowPublication(String flowId, String version, User user) {
        PublicationRequest request = requireWithdrawableRequest(
                PublicationEntityType.FLOW, flowId, version, "flow", user);
        FlowVersion flow = workflowRepository
                .findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        withdrawRequest(request, user);
        flow.setStatus(FlowStatus.DRAFT);
        flow.setApprovalStatus(FlowApprovalStatus.DRAFT);
        flow.setPublicationStatus(PublicationStatus.DRAFT);
        flow.setLastPublishError(null);
        flow.setSavedAt(Instant.now());
        flow.setSavedBy(user.getUsername());
        return workflowRepository.save(flow);
    }

    // ── Retry ────────────────────────────────────────────────────────────────

    @Override
    public SkillVersion retrySkillPublication(String skillId, String version, User user) {
        return publishSkill(skillId, version, user, Action.RETRY, null);
    }

    @Override
    public SubagentVersion retrySubagentPublication(String subagentId, String version, User user) {
        return publishSubagent(subagentId, version, user, Action.RETRY, null);
    }

    @Override
    public FlowVersion retryFlowPublication(String flowId, String version, User user) {
        return publishFlow(flowId, version, user, Action.RETRY, null);
    }

    public Object executeOnOwner(CatalogPublicationCommand command, Identity addressed, User actor) {
        requireApprover(actor);
        Objects.requireNonNull(addressed);
        Objects.requireNonNull(command.versionId());
        try (var mirror = publicationPipeline.requireMirror(addressed)) {
            return switch (command.entityType()) {
                case SKILL -> publishSkill(command.entityId(), command.version(), actor, command.action(), command.versionId());
                case SUBAGENT -> publishSubagent(command.entityId(), command.version(), actor, command.action(), command.versionId());
                case FLOW -> publishFlow(command.entityId(), command.version(), actor, command.action(), command.versionId());
            };
        }
    }

    private SkillVersion publishSkill(String id, String version, User actor, Action action, UUID addressedVersion) {
        requireApprover(actor);
        PublicationRequest request = findRequest(PublicationEntityType.SKILL, id, version);
        SkillVersion skill = skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(id, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + id + "@" + version));
        var command = new CatalogPublicationCommand(action, PublicationEntityType.SKILL, id, version, skill.getId());
        return executeRequested(command, addressedVersion, skill.getScope(), SkillVersion.class,
                () -> runRequested(action, request, actor, skill.getScope(),
                        actorId -> runPublishJob(skill, request, actorId),
                        (job, result) -> publicationTxService.completeSkillPublish(
                                skill, request, job, result, actor.getUsername())));
    }

    private SubagentVersion publishSubagent(String id, String version, User actor, Action action, UUID addressedVersion) {
        requireApprover(actor);
        PublicationRequest request = findRequest(PublicationEntityType.SUBAGENT, id, version);
        SubagentVersion subagent = subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(id, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + id + "@" + version));
        var command = new CatalogPublicationCommand(action, PublicationEntityType.SUBAGENT, id, version, subagent.getId());
        return executeRequested(command, addressedVersion, subagent.getScope(), SubagentVersion.class,
                () -> runRequested(action, request, actor, subagent.getScope(),
                        actorId -> runPublishJob(subagent, request, actorId),
                        (job, result) -> publicationTxService.completeSubagentPublish(
                                subagent, request, job, result, actor.getUsername())));
    }

    private FlowVersion publishFlow(String id, String version, User actor, Action action, UUID addressedVersion) {
        requireApprover(actor);
        PublicationRequest request = findRequest(PublicationEntityType.FLOW, id, version);
        FlowVersion flow = workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(id, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + id + "@" + version));
        validateFlowMcpReferences(flow);
        var command = new CatalogPublicationCommand(action, PublicationEntityType.FLOW, id, version, flow.getId());
        return executeRequested(command, addressedVersion, flow.getScope(), FlowVersion.class,
                () -> runRequested(action, request, actor, flow.getScope(),
                        actorId -> runPublishJob(flow, request, actorId),
                        (job, result) -> publicationTxService.completeFlowPublish(
                                flow, request, job, result, actor.getUsername())));
    }

    private PublicationRequest findRequest(PublicationEntityType type, String id, String version) {
        return publicationRepository.findRequestByEntityTypeAndEntityIdAndVersion(type, id, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for "
                        + type.name().toLowerCase(Locale.ROOT) + ": " + id + "@" + version));
    }

    private <T> T executeRequested(CatalogPublicationCommand command, UUID addressedVersion, String scope,
                                   Class<T> resultType, Supplier<T> executeLocal) {
        boolean teamScope = PublicationPipeline.isTeamScope(scope);
        if (addressedVersion != null && (!addressedVersion.equals(command.versionId()) || teamScope)) {
            throw new ValidationException("The addressed organization publication version has changed");
        }
        if (addressedVersion == null && !teamScope && publicationOwner.isPresent()) {
            return publicationOwner.get().execute(command, resultType);
        }
        try (var mirror = publicationPipeline.reserveMirror(scope)) {
            return executeLocal.get();
        }
    }

    private <T> T runRequested(Action action, PublicationRequest request, User actor, String scope,
                               Function<String, T> publish,
                               BiFunction<PublicationJob, PublicationPipeline.PublishResult, T> complete) {
        if (action == Action.APPROVE) {
            return publish.apply(publicationTxService.approveRequest(request, actor));
        }
        if (!PublicationPipeline.isTeamScope(scope)) {
            var jobs = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId());
            if (!jobs.isEmpty()) {
                var job = jobs.getFirst();
                if (mayReconcile(request, job)) {
                    return complete.apply(job, publicationPipeline.reconcile(job, request.getCanonicalName()));
                }
                if (request.getStatus() == PublicationStatus.FAILED && job.getBranchName() != null
                        && "failed".equals(job.getStep()) && !PublicationPipeline.hasDestinationBinding(job)) {
                    throw new ConflictException("The existing publication has no saved remote outcome to verify");
                }
            }
        }
        publicationTxService.retryRequest(request);
        return publish.apply(actor.getUsername());
    }

    private boolean mayReconcile(PublicationRequest request, PublicationJob job) {
        // A historical resubmission could reset the request while leaving a durable PR intent.
        // The create_pr step limits reconciliation to the existing PR lookup.
        if (job.getStatus() == PublicationJobStatus.FAILED && PublicationPipeline.CREATE_PR.equals(job.getStep())
                && (request.getStatus() == PublicationStatus.PENDING_APPROVAL || request.getStatus() == PublicationStatus.REJECTED)) {
            return true;
        }
        return PublicationPipeline.remoteMutationMayHaveStarted(job)
                && ((request.getStatus() == PublicationStatus.FAILED && job.getStatus() == PublicationJobStatus.FAILED)
                || (request.getStatus() == PublicationStatus.PUBLISHING && job.getStatus() == PublicationJobStatus.RUNNING));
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
        PublicationJob job = publicationTxService.startSkillPublish(skill, request, actor);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishSkill(skill, job);
            return publicationTxService.completeSkillPublish(skill, request, job, result, actor);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            publicationTxService.failSkillPublish(skill, request, job, error);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private SubagentVersion runPublishJob(SubagentVersion subagent, PublicationRequest request, String actor) {
        PublicationJob job = publicationTxService.startSubagentPublish(subagent, request, actor);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishSubagent(subagent, job);
            return publicationTxService.completeSubagentPublish(subagent, request, job, result, actor);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            publicationTxService.failSubagentPublish(subagent, request, job, error);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    private FlowVersion runPublishJob(FlowVersion flow, PublicationRequest request, String actor) {
        PublicationJob job = publicationTxService.startFlowPublish(flow, request, actor);
        try {
            PublicationPipeline.PublishResult result = publicationPipeline.publishFlow(flow, job);
            return publicationTxService.completeFlowPublish(flow, request, job, result, actor);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            publicationTxService.failFlowPublish(flow, request, job, error);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    // ── Shared helpers ────────────────────────────────────────────────────────

    private void upsertRequest(PublicationEntityType type, String entityId, String version,
                               String canonicalName, String actorId) {
        Instant now = Instant.now();
        PublicationRequest request = publicationRepository
                .lockRequest(type, entityId, version)
                .map(existing -> {
                    publicationTxService.prepareResubmission(existing);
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

    private void validateFlowMcpReferences(FlowVersion flow) {
        // MCP availability depends on the project selected when the flow is launched.
        flowYamlParser.parse(flow.getFlowYaml());
    }

    /**
     * Заявка под отзыв: сначала права, потом состояние.
     * <p>Порядок важен: если сперва сообщить «заявки нет», посторонний по разнице 404/403
     * перечислит, какие версии каталога ждут аппрува. Поэтому отсутствующая заявка для
     * не-аппрувера неотличима от чужой — обе дают 403.
     */
    private PublicationRequest requireWithdrawableRequest(
            PublicationEntityType type, String entityId, String version, String label, User user) {
        requireAuthenticated(user);
        PublicationRequest request = publicationRepository
                .findRequestByEntityTypeAndEntityIdAndVersion(type, entityId, version)
                .orElse(null);
        if (request == null) {
            requireApproverForbidden(user);
            throw new NotFoundException(
                    "Publication request not found for " + label + ": " + entityId + "@" + version);
        }
        if (!user.getUsername().equals(request.getAuthor())) {
            requireApproverForbidden(user);
        }
        if (request.getStatus() != PublicationStatus.PENDING_APPROVAL) {
            throw new ValidationException("Publication request is not pending approval: " + entityId + "@" + version);
        }
        return request;
    }

    private void requireAuthenticated(User user) {
        if (user == null || user.getUsername() == null || user.getUsername().isBlank()) {
            throw new ValidationException("Authenticated user is required");
        }
    }

    // Отзыв — операция по правам, а не по данным: 403, а не 400 (как у approve/reject через
    // AuthorizationService.requirePublicationAccess).
    private void requireApproverForbidden(User user) {
        if (!user.hasAnyRole(Role.FLOW_CONFIGURATOR, Role.ADMIN)) {
            throw new ForbiddenException("Only the request author or an approver can withdraw a publication request");
        }
    }

    /**
     * Возврат в DRAFT, а не REJECTED: заявку снял автор, отказа рецензента не было.
     * <p>Переход атомарный и защищён текущим статусом — иначе withdraw, прочитавший
     * PENDING_APPROVAL до коммита параллельного approve, перетёр бы APPROVED и оставил
     * сущность черновиком, пока пайплайн её публикует.
     */
    private void withdrawRequest(PublicationRequest request, User user) {
        Instant now = Instant.now();
        int withdrawn = publicationRepository.transitionIfCurrent(
                request.getId(),
                now,
                List.of(PublicationStatus.PENDING_APPROVAL),
                PublicationStatus.DRAFT);
        if (withdrawn == 0) {
            throw new ConflictException("Publication request is no longer pending approval");
        }
        request.setStatus(PublicationStatus.DRAFT);
        request.setUpdatedAt(now);
        request.setLastError(null);
        // След в аудите: без него аппрувер видит только, что элемент исчез из очереди.
        publicationRepository.saveApproval(PublicationApproval.builder()
                .id(UUID.randomUUID())
                .requestId(request.getId())
                .approver(user.getUsername())
                .decision(PublicationDecision.WITHDRAW)
                .comment("withdrawn by " + user.getUsername())
                .createdAt(now)
                .build());
    }

    /**
     * Отказ так же CAS-защищён, как approve и withdraw: слепой save перезаписал бы заявку,
     * которую автор уже отозвал (или которую параллельно забрал approve), вернув её в очередь
     * уже как REJECTED.
     */
    private void rejectRequest(PublicationRequest request, User approver, String reason) {
        Instant now = Instant.now();
        int rejected = publicationRepository.transitionIfCurrent(
                request.getId(),
                now,
                List.of(PublicationStatus.PENDING_APPROVAL),
                PublicationStatus.REJECTED);
        if (rejected == 0) {
            throw new ConflictException("Publication request is no longer pending approval");
        }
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
