package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.McpFlowReferenceValidator;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationExecution;
import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationExecution.PublishResult;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

@Service
public class PublicationService implements PublicationCommandUseCase {
    private enum Action { APPROVE, RETRY }

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final WorkflowRepository workflowRepository;
    private final FlowYamlParser flowYamlParser;
    private final McpFlowReferenceValidator mcpFlowReferenceValidator;
    private final CatalogPublicationExecution publicationExecution;
    private final PublicationTxService publicationTxService;
    private final PublicationRequestService publicationRequests;
    private final PublicationModerationService moderation;
    private final DirectFlowPublicationService directFlowPublication;
    private final CatalogOperations operations;

    public PublicationService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            WorkflowRepository workflowRepository,
            FlowYamlParser flowYamlParser,
            McpFlowReferenceValidator mcpFlowReferenceValidator,
            Optional<CatalogPublicationExecution> publicationExecution,
            PublicationTxService publicationTxService,
            PublicationRequestService publicationRequests,
            DirectFlowPublicationService directFlowPublication,
            CatalogOperations operations
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.workflowRepository = workflowRepository;
        this.flowYamlParser = flowYamlParser;
        this.mcpFlowReferenceValidator = mcpFlowReferenceValidator;
        this.publicationExecution = publicationExecution.orElse(null);
        this.publicationTxService = publicationTxService;
        this.publicationRequests = publicationRequests;
        this.moderation = new PublicationModerationService(publicationRepository, skillRepository, subagentRepository, workflowRepository);
        this.directFlowPublication = directFlowPublication;
        this.operations = operations;
    }

    private CatalogPublicationExecution requirePublicationExecution() {
        if (publicationExecution == null) {
            throw new ConflictException("Organization publication is available on API only");
        }
        return publicationExecution;
    }

    private PublishResult publishSkillContent(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException {
        return PublicationRequestService.isTeamScope(skill.getScope()) ? publishInDatabase(skill.getScope(), job) : requirePublicationExecution().publishSkill(skill, job);
    }

    private PublishResult publishSubagentContent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException {
        return PublicationRequestService.isTeamScope(subagent.getScope()) ? publishInDatabase(subagent.getScope(), job) : requirePublicationExecution().publishSubagent(subagent, job);
    }

    private PublishResult publishFlowContent(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException {
        return PublicationRequestService.isTeamScope(flow.getScope()) ? publishInDatabase(flow.getScope(), job) : requirePublicationExecution().publishFlow(flow, job);
    }

    private PublishResult publishInDatabase(String scope, PublicationJob job) {
        if (!PublicationRequestService.isTeamScope(scope)) {
            throw new ConflictException("Organization publication is available on API only");
        }
        job.beginDatabaseFinalize();
        publicationRepository.saveJob(job);
        return new PublishResult(null, null, null, PublicationJob.DB_SOURCE_REF, false);
    }

    // ── Direct publish (team scope, privileged user) ──────────────────────────

    @Transactional
    public FlowVersion directPublishFlow(FlowVersion flow, String actorId) {
        operations.lockForMutation();
        return directFlowPublication.publish(flow, actorId, job -> {
            var result = publishFlowContent(flow, job);
            return new DirectFlowPublicationService.Result(
                    result.commitSha(), result.prUrl(), result.sourceRef(), result.awaitingMerge());
        });
    }

    @Transactional
    public SkillVersion directPublishSkill(SkillVersion skill, String actorId) {
        operations.lockForMutation();
        Instant now = Instant.now();
        PublicationJob job = PublicationJob.direct(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            PublishResult result = publishSkillContent(skill, job);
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
        operations.lockForMutation();
        Instant now = Instant.now();
        PublicationJob job = PublicationJob.direct(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion(), now);
        publicationRepository.saveJob(job);
        try {
            PublishResult result = publishSubagentContent(subagent, job);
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
        operations.lockForMutation();
        publicationRequests.submit(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(),
                skill.getCanonicalName(), actorId);
    }

    @Transactional
    public void upsertSubagentRequest(SubagentVersion subagent, String actorId) {
        operations.lockForMutation();
        publicationRequests.submit(PublicationEntityType.SUBAGENT, subagent.getSubagentId(), subagent.getVersion(),
                subagent.getCanonicalName(), actorId);
    }

    @Transactional
    public void requireEditableDraft(PublicationEntityType type, String entityId, String version) {
        publicationRequests.requireEditableDraft(type, entityId, version);
    }

    // ── Approve ──────────────────────────────────────────────────────────────

    @Override
    public SkillVersion approveSkillPublication(String skillId, String version, User approver) {
        return publishSkill(skillId, version, approver, Action.APPROVE);
    }

    @Override
    public SubagentVersion approveSubagentPublication(String subagentId, String version, User approver) {
        return publishSubagent(subagentId, version, approver, Action.APPROVE);
    }

    @Override
    public FlowVersion approveFlowPublication(String flowId, String version, User approver) {
        return publishFlow(flowId, version, approver, Action.APPROVE);
    }

    @Transactional
    public SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason) {
        operations.lockForMutation();
        return moderation.rejectSkillPublication(skillId, version, approver, reason);
    }

    @Transactional
    public SkillVersion withdrawSkillPublication(String skillId, String version, User user) {
        operations.lockForMutation();
        return moderation.withdrawSkillPublication(skillId, version, user);
    }

    @Transactional
    public SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason) {
        operations.lockForMutation();
        return moderation.rejectSubagentPublication(subagentId, version, approver, reason);
    }

    @Transactional
    public SubagentVersion withdrawSubagentPublication(String subagentId, String version, User user) {
        operations.lockForMutation();
        return moderation.withdrawSubagentPublication(subagentId, version, user);
    }

    @Transactional
    public FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason) {
        operations.lockForMutation();
        return moderation.rejectFlowPublication(flowId, version, approver, reason);
    }

    @Transactional
    public FlowVersion withdrawFlowPublication(String flowId, String version, User user) {
        operations.lockForMutation();
        return moderation.withdrawFlowPublication(flowId, version, user);
    }

    // ── Retry ────────────────────────────────────────────────────────────────

    @Override
    public SkillVersion retrySkillPublication(String skillId, String version, User user) {
        return publishSkill(skillId, version, user, Action.RETRY);
    }

    @Override
    public SubagentVersion retrySubagentPublication(String subagentId, String version, User user) {
        return publishSubagent(subagentId, version, user, Action.RETRY);
    }

    @Override
    public FlowVersion retryFlowPublication(String flowId, String version, User user) {
        return publishFlow(flowId, version, user, Action.RETRY);
    }

    private SkillVersion publishSkill(String id, String version, User actor, Action action) {
        requireApprover(actor);
        PublicationRequest request = findRequest(PublicationEntityType.SKILL, id, version);
        SkillVersion skill = skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(id, version)
                .orElseThrow(() -> new NotFoundException("Skill version not found: " + id + "@" + version));
        return executeRequested(skill.getScope(),
                () -> runRequested(action, request, actor, skill.getScope(),
                        actorId -> runPublishJob(skill, request, actorId),
                        (job, result) -> publicationTxService.completeSkillPublish(
                                skill, request, job, result, actor.getUsername())));
    }

    private SubagentVersion publishSubagent(String id, String version, User actor, Action action) {
        requireApprover(actor);
        PublicationRequest request = findRequest(PublicationEntityType.SUBAGENT, id, version);
        SubagentVersion subagent = subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(id, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + id + "@" + version));
        return executeRequested(subagent.getScope(),
                () -> runRequested(action, request, actor, subagent.getScope(),
                        actorId -> runPublishJob(subagent, request, actorId),
                        (job, result) -> publicationTxService.completeSubagentPublish(
                                subagent, request, job, result, actor.getUsername())));
    }

    private FlowVersion publishFlow(String id, String version, User actor, Action action) {
        requireApprover(actor);
        PublicationRequest request = findRequest(PublicationEntityType.FLOW, id, version);
        FlowVersion flow = workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(id, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + id + "@" + version));
        validateFlowMcpReferences(flow);
        return executeRequested(flow.getScope(),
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

    private <T> T executeRequested(String scope, Supplier<T> executeLocal) {
        if (PublicationRequestService.isTeamScope(scope)) {
            return executeLocal.get();
        }
        requirePublicationExecution();
        try (var lease = operations.tryAcquire(Kind.PUBLISH)
                .orElseThrow(() -> new ConflictException("Another catalog operation is in progress"))) {
            return executeLocal.get();
        }
    }

    private <T> T runRequested(Action action, PublicationRequest request, User actor, String scope,
                               Function<String, T> publish,
                               BiFunction<PublicationJob, PublishResult, T> complete) {
        if (action == Action.APPROVE) {
            return publish.apply(publicationTxService.approveRequest(request, actor));
        }
        if (!PublicationRequestService.isTeamScope(scope)) {
            var jobs = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId());
            if (!jobs.isEmpty()) {
                var job = jobs.getFirst();
                if (mayReconcile(request, job)) {
                    try {
                        return complete.apply(job, requirePublicationExecution().reconcile(job, request.getCanonicalName()));
                    } catch (RuntimeException failure) {
                        failInterrupted(request, job, errorMessage(failure));
                        throw failure;
                    }
                }
                if (PublicationJob.PR_COMMIT_MISMATCH_STEP.equals(job.getStep())) {
                    throw new ConflictException("The merged PR contains a different publication commit; create a new version");
                }
                if (request.getStatus() == PublicationStatus.FAILED && job.getBranchName() != null
                        && "failed".equals(job.getStep()) && !PublicationProgress.hasDestinationBinding(job)) {
                    throw new ConflictException("The existing publication has no saved remote outcome to verify");
                }
            }
        }
        publicationTxService.retryRequest(request);
        return publish.apply(actor.getUsername());
    }

    /** Reconcile attempts abandoned by a process that no longer owns the catalog lease. */
    public void recoverInterruptedPublications() {
        var interrupted = new java.util.ArrayList<>(publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING));
        interrupted.addAll(publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.FAILED));
        for (PublicationRequest request : interrupted) {
            var jobs = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(request.getId());
            if (jobs.isEmpty()) continue;
            var job = jobs.getFirst();
            boolean remoteIntent = PublicationProgress.remoteMutationMayHaveStarted(job);
            boolean interruptedBeforeRemote = job.getStatus() == PublicationJobStatus.RUNNING
                    && ("catalog_prepare".equals(job.getStep()) || "git_prepare".equals(job.getStep()) || "git_commit".equals(job.getStep()));
            if (!mayReconcile(request, job) && !interruptedBeforeRemote) continue;
            try {
                if (remoteIntent) {
                    recover(request, job, null, false);
                } else {
                    failInterrupted(request, job, "Publication was interrupted before the remote operation");
                }
            } catch (RuntimeException failure) {
                // The guarded transaction may reject a lost lease; the next owner will repeat reconciliation.
                operations.checkCurrent();
            }
        }
    }

    @Override
    public void recoverPublication(UUID requestId, UUID jobId, String prUrl, boolean resumeCreatePr, User actor) {
        requireApprover(actor);
        try (var lease = operations.tryAcquire(Kind.PUBLISH)
                .orElseThrow(() -> new ConflictException("Another catalog operation is in progress"))) {
            var request = publicationRepository.findAllRequestsByOrderByCreatedAtDesc().stream()
                    .filter(item -> item.getId().equals(requestId)).findFirst()
                    .orElseThrow(() -> new NotFoundException("Publication request not found"));
            var jobs = publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId);
            if (jobs.isEmpty() || !jobs.getFirst().getId().equals(jobId)
                    || !mayReconcile(request, jobs.getFirst())) {
                throw new ConflictException("The publication attempt changed");
            }
            var job = jobs.getFirst();
            if (resumeCreatePr && !PublicationProgress.CREATE_PR.equals(job.getStep())) {
                throw new ConflictException("The publication does not have a saved PR intent");
            }
            String action = prUrl != null && !prUrl.isBlank() ? "attach_pr" : resumeCreatePr ? "resume_create_pr" : "reconcile";
            job.setLogExcerpt(job.getLogExcerpt() + "\nmanual-recovery: " + action + " by " + actor.getUsername() + " at " + Instant.now());
            publicationTxService.saveProgress(job);
            recover(request, job, prUrl, resumeCreatePr);
        }
    }

    private void recover(PublicationRequest request, PublicationJob job, String prUrl, boolean resumeCreatePr) {
        try {
            var result = requirePublicationExecution().reconcile(job, request.getCanonicalName(), prUrl, resumeCreatePr);
            var latestApproval = PublicationRequestService.latestApprove(publicationRepository, request.getId());
            String actor = latestApproval == null ? request.getAuthor() : latestApproval.getApprover();
            switch (request.getEntityType()) {
                case SKILL -> publicationTxService.completeSkillPublish(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElseThrow(), request, job, result, actor);
                case SUBAGENT -> publicationTxService.completeSubagentPublish(subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElseThrow(), request, job, result, actor);
                case FLOW -> publicationTxService.completeFlowPublish(workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElseThrow(), request, job, result, actor);
            }
        } catch (RuntimeException failure) {
            String error = errorMessage(failure);
            if (request.getStatus() != PublicationStatus.FAILED || !java.util.Objects.equals(error, request.getLastError())) {
                failInterrupted(request, job, error);
            }
            throw failure;
        }
    }

    private void failInterrupted(PublicationRequest request, PublicationJob job, String error) {
        switch (request.getEntityType()) {
            case SKILL -> publicationTxService.failSkillPublish(skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElseThrow(), request, job, error);
            case SUBAGENT -> publicationTxService.failSubagentPublish(subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElseThrow(), request, job, error);
            case FLOW -> publicationTxService.failFlowPublish(workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElseThrow(), request, job, error);
        }
    }

    private boolean mayReconcile(PublicationRequest request, PublicationJob job) {
        // A historical resubmission could reset the request while leaving a durable PR intent.
        // The create_pr step limits reconciliation to the existing PR lookup.
        if (job.getStatus() == PublicationJobStatus.FAILED && PublicationProgress.CREATE_PR.equals(job.getStep())
                && (request.getStatus() == PublicationStatus.PENDING_APPROVAL || request.getStatus() == PublicationStatus.REJECTED)) {
            return true;
        }
        return PublicationProgress.remoteMutationMayHaveStarted(job)
                && ((request.getStatus() == PublicationStatus.FAILED && job.getStatus() == PublicationJobStatus.FAILED)
                || (request.getStatus() == PublicationStatus.PUBLISHING && job.getStatus() == PublicationJobStatus.RUNNING));
    }

    // ── RunPublishJob per entity type ─────────────────────────────────────────

    private SkillVersion runPublishJob(SkillVersion skill, PublicationRequest request, String actor) {
        PublicationJob job = publicationTxService.startSkillPublish(skill, request, actor);
        try {
            PublishResult result = publishSkillContent(skill, job);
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
            PublishResult result = publishSubagentContent(subagent, job);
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
            PublishResult result = publishFlowContent(flow, job);
            return publicationTxService.completeFlowPublish(flow, request, job, result, actor);
        } catch (Exception ex) {
            String error = errorMessage(ex);
            publicationTxService.failFlowPublish(flow, request, job, error);
            throw new ValidationException("Publish failed: " + error);
        }
    }

    // ── Shared helpers ────────────────────────────────────────────────────────

    private void validateFlowMcpReferences(FlowVersion flow) {
        // MCP availability depends on the project selected when the flow is launched.
        flowYamlParser.parse(flow.getFlowYaml());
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
