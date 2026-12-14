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
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

@Service
public class PublicationService implements PublicationCommandUseCase {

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
    private final Optional<CatalogPublicationOwner> publicationOwner;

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
            Optional<CatalogPublicationOwner> publicationOwner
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
        this.publicationOwner = publicationOwner;
    }

    private CatalogPublicationExecution requirePublicationExecution() {
        if (publicationExecution == null) {
            throw new ConflictException("Organization publication requires its catalog worker");
        }
        return publicationExecution;
    }

    private PublishResult publishSkillContent(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException {
        return publicationExecution == null ? publishInDatabase(skill.getScope(), job) : publicationExecution.publishSkill(skill, job);
    }

    private PublishResult publishSubagentContent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException {
        return publicationExecution == null ? publishInDatabase(subagent.getScope(), job) : publicationExecution.publishSubagent(subagent, job);
    }

    private PublishResult publishFlowContent(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException {
        return publicationExecution == null ? publishInDatabase(flow.getScope(), job) : publicationExecution.publishFlow(flow, job);
    }

    private PublishResult publishInDatabase(String scope, PublicationJob job) {
        if (!PublicationRequestService.isTeamScope(scope)) {
            throw new ConflictException("Organization publication requires its catalog worker");
        }
        job.beginDatabaseFinalize();
        publicationRepository.saveJob(job);
        return new PublishResult(null, null, null, PublicationJob.DB_SOURCE_REF, false);
    }

    // ── Direct publish (team scope, privileged user) ──────────────────────────

    @Transactional
    public FlowVersion directPublishFlow(FlowVersion flow, String actorId) {
        return directFlowPublication.publish(flow, actorId, job -> {
            var result = publishFlowContent(flow, job);
            return new DirectFlowPublicationService.Result(
                    result.commitSha(), result.prUrl(), result.sourceRef(), result.awaitingMerge());
        });
    }

    @Transactional
    public SkillVersion directPublishSkill(SkillVersion skill, String actorId) {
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
        publicationRequests.submit(PublicationEntityType.SKILL, skill.getSkillId(), skill.getVersion(),
                skill.getCanonicalName(), actorId);
    }

    @Transactional
    public void upsertSubagentRequest(SubagentVersion subagent, String actorId) {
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

    @Transactional
    public SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason) {
        return moderation.rejectSkillPublication(skillId, version, approver, reason);
    }

    @Transactional
    public SkillVersion withdrawSkillPublication(String skillId, String version, User user) {
        return moderation.withdrawSkillPublication(skillId, version, user);
    }

    @Transactional
    public SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason) {
        return moderation.rejectSubagentPublication(subagentId, version, approver, reason);
    }

    @Transactional
    public SubagentVersion withdrawSubagentPublication(String subagentId, String version, User user) {
        return moderation.withdrawSubagentPublication(subagentId, version, user);
    }

    @Transactional
    public FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason) {
        return moderation.rejectFlowPublication(flowId, version, approver, reason);
    }

    @Transactional
    public FlowVersion withdrawFlowPublication(String flowId, String version, User user) {
        return moderation.withdrawFlowPublication(flowId, version, user);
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
        try (var mirror = requirePublicationExecution().requireMirror(addressed)) {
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
        boolean teamScope = PublicationRequestService.isTeamScope(scope);
        if (addressedVersion != null && (!addressedVersion.equals(command.versionId()) || teamScope)) {
            throw new ValidationException("The addressed organization publication version has changed");
        }
        if (addressedVersion == null && !teamScope && publicationOwner.isPresent()) {
            return publicationOwner.get().execute(command, resultType);
        }
        if (teamScope) {
            return executeLocal.get();
        }
        try (var mirror = requirePublicationExecution().requireMirror(null)) {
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
                    return complete.apply(job, requirePublicationExecution().reconcile(job, request.getCanonicalName()));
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
