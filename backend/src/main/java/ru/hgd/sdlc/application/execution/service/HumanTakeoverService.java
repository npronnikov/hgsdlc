package ru.hgd.sdlc.application.execution.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

@Service
public class HumanTakeoverService {
    private static final Logger log = LoggerFactory.getLogger(HumanTakeoverService.class);

    private final HumanApprovalContract approvalContract;
    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final RunBranchSyncService runBranchSyncService;
    private final RunStateTxService runStateTxService;
    private final GateApproveCommitService gateApproveCommitService;
    private final GateCommitIdentityResolver gateCommitIdentityResolver;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateTransitionService gateTransitionService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunScopeSnapshotService runScopeSnapshotService;
    private final IdentityPort identityPort;
    private final ClockPort clockPort;
    private final RunWorkflowLockService runWorkflowLockService;
    private final BenchGatePolicyService benchGatePolicyService;
    private final GateReviewPolicyService gateReviewPolicyService;
    private final ProjectPublicationTemplateService projectPublicationTemplateService;
    private final InstructionTemplateRenderer templateRenderer;
    private final StepContextResolver stepContextResolver;

    public HumanTakeoverService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            GateDecisionPolicyService gateDecisionPolicyService,
            RunBranchSyncService runBranchSyncService,
            RunStateTxService runStateTxService,
            GateApproveCommitService gateApproveCommitService,
            GateCommitIdentityResolver gateCommitIdentityResolver,
            GateStepSummaryBuilder gateStepSummaryBuilder,
            GateTransitionService gateTransitionService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunScopeSnapshotService runScopeSnapshotService,
            IdentityPort identityPort,
            ClockPort clockPort,
            RunWorkflowLockService runWorkflowLockService,
            BenchGatePolicyService benchGatePolicyService,
            GateReviewPolicyService gateReviewPolicyService,
            HumanApprovalContract approvalContract,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            InstructionTemplateRenderer templateRenderer,
            StepContextResolver stepContextResolver
    ) {
        this.approvalContract = approvalContract;
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.runBranchSyncService = runBranchSyncService;
        this.runStateTxService = runStateTxService;
        this.gateApproveCommitService = gateApproveCommitService;
        this.gateCommitIdentityResolver = gateCommitIdentityResolver;
        this.gateStepSummaryBuilder = gateStepSummaryBuilder;
        this.gateTransitionService = gateTransitionService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.runScopeSnapshotService = runScopeSnapshotService;
        this.identityPort = identityPort;
        this.clockPort = clockPort;
        this.runWorkflowLockService = runWorkflowLockService;
        this.benchGatePolicyService = benchGatePolicyService;
        this.gateReviewPolicyService = gateReviewPolicyService;
        this.projectPublicationTemplateService = projectPublicationTemplateService;
        this.templateRenderer = templateRenderer;
        this.stepContextResolver = stepContextResolver;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult startTakeover(UUID gateId, StartTakeoverCommand command, User user) {
        UUID runId = getGate(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> startTakeoverLocked(null, gateId, command, user));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult startOwnedTakeover(RunWork work, UUID gateId, StartTakeoverCommand command, User user) {
        return runWorkflowLockService.withLock(work.runId(), () -> startTakeoverLocked(work, gateId, command, user));
    }

    private GateActionResult startTakeoverLocked(RunWork work, UUID gateId, StartTakeoverCommand command, User user) {
        GateContext ctx = loadContext(gateId, user, command.expectedGateVersion(), true);
        requireCurrentWork(work, ctx);
        if (ctx.run().getStatus() != RunStatus.WAITING_GATE) {
            throw new ConflictException("Run is not waiting at a gate");
        }
        requireRunWorkspaceNotCleared(ctx.run());

        String takeoverMode = normalizeTakeoverMode(command.takeoverMode());
        String actorId = identityPort.resolveActorId(user);
        Instant now = clockPort.now();
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(ctx.run());
        if (repositories.isEmpty()) {
            throw new ValidationException("Run has no repository workspaces");
        }
        for (RunRepositoryWorkspace repository : repositories) {
            runBranchSyncService.ensureOnWorkBranch(ctx.run(), repository);
        }
        Map<String, String> currentHeadShas = captureCurrentHeadShas(ctx.run(), repositories);
        Map<String, Object> reviewBaselinePayload = reviewBaselinePayload(
                ctx.gate().getPayloadJson(),
                repositories,
                currentHeadShas
        );
        resetTakeoverSessionMetadata(reviewBaselinePayload);
        List<TakeoverRepositoryState> repositoryStates = startRepositoryTakeover(
                ctx,
                command,
                user,
                takeoverMode,
                repositories
        );
        TakeoverRepositoryState primaryState = repositoryStates.getFirst();
        List<RunScopeChangeEntry> runScopeBaseline = runScopeSnapshotService.listRunScopeChanges(ctx.run());
        Map<String, Object> startedAuditPayload = jsonPayloads.mapOf(
                "takeover_branch", ctx.run().getWorkBranch(),
                "takeover_base_head_sha", primaryState.baseHeadSha(),
                "takeover_remote_name", "origin",
                "takeover_mode", takeoverMode,
                "takeover_snapshot_commit_sha", primaryState.snapshotCommitSha(),
                "takeover_repositories", repositoryStates.stream()
                        .map(this::repositoryStatePayload)
                        .toList(),
                "comment", TextUtil.trimToNull(command.comment())
        );

        // Git cannot participate in the database transaction. Keep the prior gate payload intact
        // until all idempotent snapshot/push work succeeds, then atomically transition the run and
        // gate and replace the previous takeover-session metadata.
        var transition = new RunStateTxService.HumanTakeoverStartCommand(
                ctx.run().getId(),
                ctx.gate().getId(),
                ctx.gate().getNodeExecutionId(),
                command.expectedGateVersion(),
                ctx.run().getResourceVersion(),
                ctx.execution().getResourceVersion(),
                takeoverPayload(
                        reviewBaselinePayload,
                        ctx.run().getWorkBranch(),
                        primaryState.baseHeadSha(),
                        "origin",
                        actorId,
                        now,
                        primaryState.snapshotCommitSha(),
                        command.comment(),
                        takeoverMode,
                        repositoryStates,
                        runScopeBaseline,
                        command.ownerRequestId()
                ),
                actorId,
                startedAuditPayload
        );
        return work == null ? runStateTxService.startHumanTakeover(transition)
                : runStateTxService.startHumanTakeover(work, transition);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user) {
        UUID runId = getGate(gateId).getRunId();
        return runWorkflowLockService.withLock(runId, () -> completeTakeoverLocked(null, gateId, command, user));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult completeOwnedTakeover(RunWork work, UUID gateId, CompleteTakeoverCommand command, User user) {
        return runWorkflowLockService.withLock(work.runId(), () -> completeTakeoverLocked(work, gateId, command, user));
    }

    private GateActionResult completeTakeoverLocked(RunWork work, UUID gateId, CompleteTakeoverCommand command, User user) {
        GateContext ctx = loadContext(gateId, user, command.expectedGateVersion(), false);
        requireCurrentWork(work, ctx);
        if (ctx.run().getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Run is not in human takeover");
        }
        requireRunWorkspaceNotCleared(ctx.run());

        String actorId = identityPort.resolveActorId(user);
        String completionMode = command.completionMode().apiValue();
        TakeoverMetadata metadata;
        try {
            metadata = parseTakeoverMetadata(ctx.gate());
        } catch (ValidationException ex) {
            TakeoverMetadata fallback = fallbackTakeoverMetadata(ctx.gate());
            appendContinueRequested(ctx, actorId, completionMode, fallback, command);
            appendTakeoverFailure(
                    ctx, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, actorId, completionMode,
                    fallback, List.of(), command, "takeover_metadata_invalid",
                    "Takeover repository metadata is invalid", "metadata_validation", repositoryAlias(ex, List.of())
            );
            throw ex;
        }
        appendContinueRequested(ctx, actorId, completionMode, metadata, command);

        String transitionTargetNodeId = null;
        if (command.completionMode().approvesGate()) {
            transitionTargetNodeId = ctx.node().getHandlerTransition(TransitionName.ON_APPROVE);
            try {
                gateTransitionService.validateTransition(ctx.run(), transitionTargetNodeId, TransitionName.ON_APPROVE);
            } catch (RuntimeException ex) {
                logTakeoverStageFailure("transition_validation", ctx, null, ex);
                appendTakeoverFailure(
                        ctx, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, actorId, completionMode,
                        metadata, List.of(), command, "takeover_transition_invalid",
                        "Takeover approval transition is invalid", "transition_validation", null
                );
                throw sanitizedException(ex, "Takeover approval transition is invalid");
            }
        }

        GateCommitIdentityResolver.ApprovalIdentity approvalIdentity = null;
        if (command.completionMode().approvesGate()) {
            try {
                if (user == null || TextUtil.trimToNull(user.getUsername()) == null) {
                    throw new ValidationException("Human approval username is required");
                }
                approvalIdentity = gateCommitIdentityResolver.resolve(ctx.run().getProjectId(), user.getUsername());
            } catch (RuntimeException ex) {
                logTakeoverStageFailure("approval_identity", ctx, null, ex);
                appendTakeoverFailure(
                        ctx, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, actorId, completionMode,
                        metadata, List.of(), command, "takeover_approval_identity_invalid",
                        "Approval Git identity is invalid", "approval_identity", null
                );
                throw sanitizedException(ex, "Approval Git identity is invalid");
            }
        }
        List<TakeoverRepositoryCompletion> repositoryCompletions = List.of();
        if (isIdeMode(metadata.takeoverMode())) {
            try {
                repositoryCompletions = fetchAndResetTakeoverRepositories(ctx.run(), ctx.gate(), metadata, command);
            } catch (ConflictException | ValidationException ex) {
                List<TakeoverRepositoryCompletion> collected = collectedCompletions(ex);
                String failureMessage = safeMessage(ex, "Takeover repository validation failed");
                appendTakeoverFailure(
                        ctx, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, actorId, completionMode,
                        metadata, collected, command,
                        errorCode(ex, "takeover_repository_validation_failed"),
                        failureMessage,
                        "repository_validation", repositoryAlias(ex, List.of())
                );
                if (!(ex instanceof TakeoverRepositoryException)) {
                    logTakeoverStageFailure("repository_validation", ctx, repositoryAlias(ex, collected), ex);
                }
                throw sanitizedException(ex, failureMessage);
            } catch (RuntimeException ex) {
                List<TakeoverRepositoryCompletion> collected = collectedCompletions(ex);
                String failureMessage = safeMessage(ex, "Repository fetch failed");
                appendTakeoverFailure(
                        ctx, AuditEvent.HUMAN_TAKEOVER_FETCH_FAILED, actorId, completionMode,
                        metadata, collected, command,
                        errorCode(ex, "takeover_repository_fetch_failed"),
                        failureMessage,
                        "repository_fetch", repositoryAlias(ex, List.of())
                );
                if (!(ex instanceof TakeoverRepositoryException)) {
                    logTakeoverStageFailure("repository_fetch", ctx, repositoryAlias(ex, collected), ex);
                }
                throw sanitizedException(ex, failureMessage);
            }
        }

        boolean approveGate = command.completionMode().approvesGate();
        String remoteHeadSha = repositoryCompletions.isEmpty()
                ? null
                : repositoryCompletions.getFirst().remoteHeadSha();
        Map<String, Object> completedPayload = completedTakeoverPayload(
                ctx.gate().getPayloadJson(),
                command.comment(),
                command.completionMode().apiValue(),
                actorId,
                remoteHeadSha,
                repositoryCompletions
        );
        if (command.ownerRequestId() != null) {
            completedPayload.put(TakeoverReplyRecovery.COMPLETION_REQUEST_ID, command.ownerRequestId().toString());
        }
        Map<String, Object> completionAuditPayload = jsonPayloads.mapOf(
                "takeover_branch", metadata.branch(),
                "takeover_base_head_sha", metadata.baseHeadSha(),
                "takeover_remote_head_sha", remoteHeadSha,
                "takeover_completed_repositories", repositoryCompletionPayloads(repositoryCompletions),
                "completion_mode", completionMode,
                "gate_status_after", approveGate ? "approved" : approvalContract.takeoverOrigin(ctx.gate().getPayloadJson()).name().toLowerCase(java.util.Locale.ROOT),
                "run_status_after", approveGate ? "queued" : "waiting_gate",
                "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                "comment", TextUtil.trimToNull(command.comment())
        );
        if (!approveGate) {
            try {
                if (work == null) {
                    return runStateTxService.returnHumanTakeoverToGate(ctx.run().getId(), ctx.gate().getId(),
                            ctx.gate().getNodeExecutionId(), command.expectedGateVersion(), completedPayload,
                            actorId, completionAuditPayload);
                }
                var repositories = runRepositoryWorkspaceService.repositoriesForRun(ctx.run());
                var heads = captureCurrentHeadShas(ctx.run(), repositories);
                completedPayload.put(GateApproveCommitService.REVIEW_HEAD_SHAS, heads);
                completedPayload.put(GateApproveCommitService.REVIEW_TREE_SHAS,
                        gateApproveCommitService.captureReviewTreeShas(ctx.run(), heads));
                return runStateTxService.returnHumanTakeoverToGate(work, ctx.run().getId(), ctx.gate().getId(),
                        ctx.gate().getNodeExecutionId(), command.expectedGateVersion(), completedPayload,
                        actorId, completionAuditPayload);
            } catch (RuntimeException ex) {
                logTakeoverStageFailure("atomic_completion", ctx, null, ex);
                appendTakeoverFailure(
                        ctx, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, actorId, completionMode,
                        metadata, repositoryCompletions, command, "takeover_completion_validation_failed",
                        "Takeover completion conflicted with current state", "atomic_completion", null
                );
                throw safeCompletionException(ex);
            }
        }

        List<GateApproveCommitService.RepositoryCommitResult> approveCommits;
        try {
            approveCommits = gateApproveCommitService.commitApproveRepositories(
                    ctx.run(),
                    ctx.gate(),
                    command.comment(),
                    user.getUsername(),
                    approvalIdentity
            );
        } catch (RuntimeException ex) {
            String repositoryAlias = repositoryAlias(ex, repositoryCompletions);
            logTakeoverStageFailure("approval_git", ctx, repositoryAlias, ex);
            appendTakeoverFailure(
                    ctx, AuditEvent.HUMAN_TAKEOVER_FETCH_FAILED, actorId, completionMode,
                    metadata, repositoryCompletions, command, "takeover_approval_git_failed",
                    "Approval repository commit failed", "approval_git",
                    repositoryAlias
            );
            throw new IllegalStateException("Human takeover approval Git operation failed");
        }
        String approveCommitSha = approveCommits.stream()
                .filter(result -> TextUtil.trimToNull(result.commitSha()) != null)
                .map(GateApproveCommitService.RepositoryCommitResult::commitSha)
                .findFirst()
                .orElse(null);
        Map<String, Object> approveCommitAuditPayload = jsonPayloads.mapOf(
                "commit_sha", approveCommitSha,
                "repositories", approveCommits.stream()
                        .map(result -> jsonPayloads.mapOf(
                                "alias", result.alias(),
                                "status", result.status(),
                                "commit_sha", result.commitSha()
                        ))
                        .toList()
        );
        try {
            var transition = new RunStateTxService.HumanTakeoverApprovalCommand(
                    ctx.run().getId(),
                    ctx.gate().getId(),
                    ctx.gate().getNodeExecutionId(),
                    command.expectedGateVersion(),
                    completedPayload,
                    actorId,
                    jsonPayloads.mapOf(
                            "comment", TextUtil.trimToNull(command.comment()),
                            "reviewed_artifact_version_ids", java.util.List.of()
                    ),
                    approveCommitAuditPayload,
                    completionAuditPayload,
                    jsonPayloads.toJson(gateStepSummaryBuilder.buildGateApproveStepSummary(
                            ctx.node(),
                            ctx.execution(),
                            TextUtil.trimToNull(command.comment())
                    )),
                    transitionTargetNodeId
            );
            return work == null ? runStateTxService.approveHumanTakeover(transition)
                    : runStateTxService.approveHumanTakeover(work, transition);
        } catch (RuntimeException ex) {
            logTakeoverStageFailure("atomic_completion", ctx, null, ex);
            appendTakeoverFailure(
                    ctx, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, actorId, completionMode,
                    metadata, repositoryCompletions, command, "takeover_completion_validation_failed",
                    "Takeover completion conflicted with current state", "atomic_completion", null
            );
            throw safeCompletionException(ex);
        }
    }

    private static void requireCurrentWork(RunWork work, GateContext ctx) {
        if (work != null && (!work.runId().equals(ctx.run().getId())
                || work.resourceVersion() != ctx.run().getResourceVersion()
                || !Objects.equals(work.attemptId(), ctx.execution().getId()))) {
            throw new ConflictException("Run changed during human takeover");
        }
    }

    private GateContext loadContext(UUID gateId, User user, Long expectedGateVersion, boolean start) {
        GateInstanceEntity gate = getGate(gateId);
        RunEntity run = getRun(gate.getRunId());
        // takeover — тоже ручное решение по гейту: политика эксперимента обязательна и здесь
        benchGatePolicyService.enforceHumanDecisionAllowed(run, user);
        if (start) {
            gateDecisionPolicyService.validateStartTakeoverGateState(gate, expectedGateVersion);
        } else {
            gateDecisionPolicyService.validateCompleteTakeoverGateState(gate, expectedGateVersion);
        }
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        gateReviewPolicyService.requireTakeoverAction(gate, run, user);
        NodeExecutionEntity execution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        return new GateContext(gate, run, node, execution);
    }

    private void appendContinueRequested(
            GateContext ctx,
            String actorId,
            String completionMode,
            TakeoverMetadata metadata,
            CompleteTakeoverCommand command
    ) {
        auditTxService.appendAudit(
                ctx.run().getId(),
                ctx.gate().getNodeExecutionId(),
                ctx.gate().getId(),
                AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED,
                ActorType.HUMAN,
                actorId,
                jsonPayloads.mapOf(
                        "takeover_branch", metadata.branch(),
                        "takeover_base_head_sha", metadata.baseHeadSha(),
                        "completion_mode", completionMode,
                        "expected_remote_head_sha", TextUtil.trimToNull(command.expectedRemoteHeadSha()),
                        "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                        "comment", TextUtil.trimToNull(command.comment())
                )
        );
    }

    private void appendTakeoverFailure(
            GateContext ctx,
            String eventType,
            String actorId,
            String completionMode,
            TakeoverMetadata metadata,
            List<TakeoverRepositoryCompletion> repositoryCompletions,
            CompleteTakeoverCommand command,
            String errorCode,
            String errorMessage,
            String errorCategory,
            String repositoryAlias
    ) {
        auditTxService.appendAudit(
                ctx.run().getId(),
                ctx.gate().getNodeExecutionId(),
                ctx.gate().getId(),
                eventType,
                ActorType.HUMAN,
                actorId,
                jsonPayloads.mapOf(
                        "takeover_branch", metadata.branch(),
                        "takeover_base_head_sha", metadata.baseHeadSha(),
                        "takeover_remote_head_sha", repositoryCompletions.isEmpty()
                                ? null
                                : repositoryCompletions.getFirst().remoteHeadSha(),
                        "takeover_completed_repositories", repositoryCompletionPayloads(repositoryCompletions),
                        "completion_mode", completionMode,
                        "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                        "error_code", errorCode,
                        "error_message", errorMessage,
                        "error_category", errorCategory,
                        "repository_alias", repositoryAlias
                )
        );
    }

    private TakeoverMetadata fallbackTakeoverMetadata(GateInstanceEntity gate) {
        try {
            Map<String, Object> payload = jsonPayloads.parseMap(gate.getPayloadJson());
            return new TakeoverMetadata(
                    asString(payload.get("takeover_branch")),
                    asString(payload.get("takeover_base_head_sha")),
                    asString(payload.get("takeover_remote_name")),
                    normalizeTakeoverMode(asString(payload.get("takeover_mode"))),
                    List.of()
            );
        } catch (RuntimeException ignored) {
            return new TakeoverMetadata(null, null, null, "ide", List.of());
        }
    }

    private String errorCode(RuntimeException error, String fallback) {
        return error instanceof TakeoverRepositoryException repositoryError
                ? repositoryError.errorCode()
                : fallback;
    }

    private String safeMessage(RuntimeException error, String fallback) {
        if (error instanceof TakeoverRepositoryException repositoryError) {
            return repositoryError.safeMessage();
        }
        if (error instanceof TakeoverMetadataValidationException) {
            return error.getMessage();
        }
        return fallback;
    }

    private String repositoryAlias(Throwable error, List<TakeoverRepositoryCompletion> repositoryCompletions) {
        if (error instanceof TakeoverRepositoryException repositoryError) {
            return repositoryError.repositoryAlias();
        }
        if (error instanceof TakeoverMetadataValidationException metadataError) {
            return metadataError.repositoryAlias();
        }
        return repositoryCompletions.size() == 1 ? repositoryCompletions.getFirst().alias() : null;
    }

    private List<TakeoverRepositoryCompletion> collectedCompletions(Throwable error) {
        return error instanceof TakeoverRepositoryException repositoryError
                ? repositoryError.collectedCompletions()
                : List.of();
    }

    private RuntimeException safeCompletionException(RuntimeException error) {
        if (error instanceof ConflictException) {
            return sanitizedException(error, "Human takeover completion conflicted with current state");
        }
        if (error instanceof ValidationException) {
            return sanitizedException(error, "Human takeover completion validation failed");
        }
        return sanitizedException(error, "Human takeover completion failed");
    }

    private RuntimeException sanitizedException(RuntimeException error, String safeMessage) {
        if (error instanceof ConflictException) {
            return new ConflictException(safeMessage);
        }
        if (error instanceof ValidationException) {
            return new ValidationException(safeMessage);
        }
        return new IllegalStateException(safeMessage);
    }

    private void logTakeoverStageFailure(
            String stage,
            GateContext ctx,
            String repositoryAlias,
            RuntimeException error
    ) {
        log.warn(
                "human_takeover_stage_failed stage={} run_id={} gate_id={} repository_alias={} error_class={}",
                stage,
                ctx.run().getId(),
                ctx.gate().getId(),
                repositoryAlias,
                error.getClass().getSimpleName()
        );
    }

    private void logTakeoverRepositoryStageFailure(
            String stage,
            RunEntity run,
            GateInstanceEntity gate,
            String repositoryAlias,
            RuntimeException error
    ) {
        log.warn(
                "human_takeover_stage_failed stage={} run_id={} gate_id={} repository_alias={} error_class={}",
                stage,
                run.getId(),
                gate.getId(),
                repositoryAlias,
                error.getClass().getSimpleName()
        );
    }

    private Map<String, Object> takeoverPayload(
            Map<String, Object> existingPayload,
            String branch,
            String baseHeadSha,
            String remoteName,
            String actorId,
            Instant startedAt,
            String snapshotCommitSha,
            String comment,
            String takeoverMode,
            List<TakeoverRepositoryState> repositoryStates,
            List<RunScopeChangeEntry> runScopeBaseline,
            UUID ownerRequestId
    ) {
        Map<String, Object> payload = new LinkedHashMap<>(existingPayload);
        var sessionId = ownerRequestId == null ? UUID.randomUUID() : ownerRequestId;
        payload.put(TakeoverReplyRecovery.SESSION_ID, sessionId.toString());
        payload.put("takeover_branch", branch);
        payload.put("takeover_base_head_sha", baseHeadSha);
        payload.put("takeover_remote_name", remoteName);
        payload.put("takeover_mode", takeoverMode);
        payload.put("takeover_started_by", actorId);
        payload.put("takeover_started_at", startedAt);
        if (snapshotCommitSha != null) {
            payload.put("takeover_snapshot_commit_sha", snapshotCommitSha);
        }
        if (TextUtil.trimToNull(comment) != null) {
            payload.put("takeover_comment", TextUtil.trimToNull(comment));
        }
        payload.put("takeover_repositories", repositoryStates.stream()
                .map(this::repositoryStatePayload)
                .toList());
        payload.put("takeover_run_scope_baseline", runScopeBaseline.stream()
                .map(this::runScopeChangePayload)
                .toList());
        return payload;
    }

    private void resetTakeoverSessionMetadata(Map<String, Object> payload) {
        payload.remove(TakeoverReplyRecovery.SESSION_ID);
        payload.remove(TakeoverReplyRecovery.COMPLETION_REQUEST_ID);
        payload.remove("takeover_branch");
        payload.remove("takeover_base_head_sha");
        payload.remove("takeover_repository_base_head_shas");
        payload.remove("takeover_remote_name");
        payload.remove("takeover_mode");
        payload.remove("takeover_started_by");
        payload.remove("takeover_started_at");
        payload.remove("takeover_snapshot_commit_sha");
        payload.remove("takeover_comment");
        payload.remove("takeover_repositories");
        payload.remove("takeover_run_scope_baseline");
        payload.remove("takeover_completed_by");
        payload.remove("takeover_completed_at");
        payload.remove("takeover_completion_mode");
        payload.remove("takeover_remote_head_sha");
        payload.remove("takeover_completed_repositories");
        payload.remove("takeover_complete_comment");
    }

    private Map<String, String> captureCurrentHeadShas(
            RunEntity run,
            List<RunRepositoryWorkspace> repositories
    ) {
        Map<String, String> currentHeadShas = new LinkedHashMap<>();
        for (RunRepositoryWorkspace repository : repositories) {
            currentHeadShas.put(repository.alias(), runBranchSyncService.resolveHead(run, repository));
        }
        return currentHeadShas;
    }

    private Map<String, Object> reviewBaselinePayload(
            String existingPayloadJson,
            List<RunRepositoryWorkspace> repositories,
            Map<String, String> currentHeadShas
    ) {
        Map<String, Object> payload = jsonPayloads.parseMap(existingPayloadJson);
        Map<String, String> reviewBaseHeadShas = new LinkedHashMap<>();
        Object existingReviewBaseHeadShas = payload.get("review_base_head_shas");
        if (existingReviewBaseHeadShas instanceof Map<?, ?> existingValues) {
            existingValues.forEach((alias, headSha) -> {
                String normalizedAlias = alias instanceof String value ? TextUtil.trimToNull(value) : null;
                String normalizedHeadSha = headSha instanceof String value ? TextUtil.trimToNull(value) : null;
                if (normalizedAlias != null && normalizedHeadSha != null) {
                    reviewBaseHeadShas.put(normalizedAlias, normalizedHeadSha);
                }
            });
        }
        String primaryAlias = repositories.isEmpty() ? null : repositories.getFirst().alias();
        String existingPrimaryHeadSha = payload.get("review_base_head_sha") instanceof String value
                ? TextUtil.trimToNull(value)
                : null;
        if (primaryAlias != null && existingPrimaryHeadSha != null) {
            reviewBaseHeadShas.putIfAbsent(primaryAlias, existingPrimaryHeadSha);
        }
        currentHeadShas.forEach(reviewBaseHeadShas::putIfAbsent);
        payload.put("review_base_head_shas", reviewBaseHeadShas);
        String primaryReviewBaseHeadSha = primaryAlias == null ? null : reviewBaseHeadShas.get(primaryAlias);
        if (primaryReviewBaseHeadSha == null) {
            payload.remove("review_base_head_sha");
        } else {
            payload.put("review_base_head_sha", primaryReviewBaseHeadSha);
        }
        return payload;
    }

    private Map<String, Object> runScopeChangePayload(RunScopeChangeEntry entry) {
        return jsonPayloads.mapOf(
                "path", entry.path(),
                "status", entry.status(),
                "size_bytes", entry.sizeBytes(),
                "checksum", entry.checksum()
        );
    }

    private List<TakeoverRepositoryState> startRepositoryTakeover(
            GateContext ctx,
            StartTakeoverCommand command,
            User user,
            String takeoverMode,
            List<RunRepositoryWorkspace> repositories
    ) {
        // Грязность определяется один раз на репозиторий: ниже остаётся только коммит,
        // поэтому git status не повторяется, а сообщение рендерится до первой git-мутации.
        Set<String> dirtyAliases = new LinkedHashSet<>();
        for (RunRepositoryWorkspace repository : repositories) {
            if (runBranchSyncService.hasUncommittedChanges(ctx.run(), repository)) {
                dirtyAliases.add(repository.alias());
            }
        }
        String commitMessage = dirtyAliases.isEmpty() ? null : renderSnapshotCommitMessage(
                ctx.run(), ctx.gate(), command.comment(), user
        );
        List<TakeoverRepositoryState> states = new ArrayList<>();
        for (RunRepositoryWorkspace repository : repositories) {
            runBranchSyncService.configureLocalGitIdentity(ctx.run(), repository);
            String snapshotCommitSha = dirtyAliases.contains(repository.alias())
                    ? runBranchSyncService.createHandoffSnapshotCommit(ctx.run(), repository, commitMessage)
                    : null;
            if (isIdeMode(takeoverMode)) {
                runBranchSyncService.pushWorkBranch(ctx.run(), repository, "origin");
            }
            String baseHeadSha = runBranchSyncService.resolveHead(ctx.run(), repository);
            states.add(new TakeoverRepositoryState(
                    repository.alias(),
                    repository.workBranch(),
                    "origin",
                    baseHeadSha,
                    snapshotCommitSha
            ));
        }
        return states;
    }

    private String renderSnapshotCommitMessage(RunEntity run, GateInstanceEntity gate, String comment, User user) {
        String template = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId())
                .takeoverSnapshotCommitMessageTemplate();
        try {
            String rendered = templateRenderer.renderTemplate(
                    "takeover_snapshot_commit_message",
                    template,
                    snapshotTemplateModel(run, gate, comment, user)
            ).replace("\r\n", "\n").trim();
            if (rendered.isBlank()) {
                throw new ValidationException("Takeover snapshot commit message template rendered an empty message");
            }
            return rendered;
        } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
            throw new ValidationException("Takeover snapshot commit message template failed: " + ex.getMessage());
        }
    }

    /**
     * Те же корни, что у шаблона коммита согласования ({@code run}, {@code env}, {@code step},
     * {@code gate}, {@code comment}), плюс специфичный для перехвата корень {@code takeover}.
     */
    private Map<String, Object> snapshotTemplateModel(
            RunEntity run,
            GateInstanceEntity gate,
            String comment,
            User user
    ) {
        Map<String, Object> model = new LinkedHashMap<>(
                stepContextResolver.resolve(run, gateDecisionPolicyService.parseFlowSnapshot(run))
        );
        Map<String, Object> runModel = asMap(model.get("run"));
        runModel.put("work_branch", run.getWorkBranch());
        model.put("run", runModel);
        Map<String, Object> gateModel = new LinkedHashMap<>();
        gateModel.put("id", gate.getId() == null ? null : gate.getId().toString());
        gateModel.put("node_id", gate.getNodeId());
        gateModel.put("kind", gate.getGateKind() == null
                ? null : gate.getGateKind().name().toLowerCase(java.util.Locale.ROOT));
        gateModel.put("status", gate.getStatus() == null
                ? null : gate.getStatus().name().toLowerCase(java.util.Locale.ROOT));
        String normalizedComment = TextUtil.trimToNull(comment);
        if (normalizedComment != null) {
            gateModel.put("comment", normalizedComment);
            model.put("comment", normalizedComment);
        }
        model.put("gate", gateModel);
        Map<String, Object> takeover = new LinkedHashMap<>();
        String username = user == null ? null : TextUtil.trimToNull(user.getUsername());
        if (username != null) {
            takeover.put("username", username);
        }
        if (normalizedComment != null) {
            takeover.put("comment", normalizedComment);
        }
        model.put("takeover", takeover);
        return model;
    }

    private Map<String, Object> asMap(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        }
        return result;
    }

    private List<TakeoverRepositoryCompletion> fetchAndResetTakeoverRepositories(
            RunEntity run,
            GateInstanceEntity gate,
            TakeoverMetadata metadata,
            CompleteTakeoverCommand command
    ) {
        Map<String, TakeoverRepositoryMetadata> metadataByAlias = metadata.repositories().stream()
                .collect(java.util.stream.Collectors.toMap(
                        TakeoverRepositoryMetadata::alias,
                        repository -> repository,
                        (left, ignored) -> left
                ));
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        if (repositories.size() > 1) {
            for (RunRepositoryWorkspace repository : repositories) {
                if (!metadataByAlias.containsKey(repository.alias())) {
                    throw new TakeoverMetadataValidationException(
                            repository.alias(),
                            "Takeover metadata is missing for repository " + repository.alias()
                    );
                }
            }
        }
        String firstRemoteHeadSha = null;
        boolean changed = false;
        List<TakeoverRepositoryReset> pendingResets = new ArrayList<>();
        List<TakeoverRepositoryCompletion> fetchedCompletions = new ArrayList<>();
        for (RunRepositoryWorkspace repository : repositories) {
            TakeoverRepositoryMetadata repositoryMetadata = metadataByAlias.get(repository.alias());
            if (repositoryMetadata == null) {
                repositoryMetadata = new TakeoverRepositoryMetadata(
                        repository.alias(),
                        metadata.branch(),
                        metadata.remoteName(),
                        metadata.baseHeadSha()
                );
            }
            String remoteHeadSha;
            try {
                remoteHeadSha = runBranchSyncService.fetchBranch(
                        run,
                        repository,
                        repositoryMetadata.remoteName(),
                        repositoryMetadata.branch()
                );
            } catch (RuntimeException ex) {
                logTakeoverRepositoryStageFailure("fetch", run, gate, repository.alias(), ex);
                throw new TakeoverRepositoryFetchException(
                        repository.alias(),
                        "takeover_repository_fetch_failed",
                        "Repository fetch failed",
                        fetchedCompletions
                );
            }
            if (TextUtil.trimToNull(remoteHeadSha) == null) {
                throw new TakeoverRepositoryFetchException(
                        repository.alias(),
                        "takeover_remote_head_invalid",
                        "Fetched repository head is missing",
                        fetchedCompletions
                );
            }
            fetchedCompletions.add(new TakeoverRepositoryCompletion(
                    repository.alias(),
                    repositoryMetadata.branch(),
                    repositoryMetadata.remoteName(),
                    repositoryMetadata.baseHeadSha(),
                    remoteHeadSha
            ));
            if (firstRemoteHeadSha == null) {
                firstRemoteHeadSha = remoteHeadSha;
                if (command.expectedRemoteHeadSha() != null
                        && !command.expectedRemoteHeadSha().equalsIgnoreCase(remoteHeadSha)) {
                    throw new TakeoverRepositoryConflictException(
                            repository.alias(),
                            "takeover_expected_remote_head_mismatch",
                            "expected_remote_head_sha mismatch",
                            fetchedCompletions
                    );
                }
            }
            if (!repositoryMetadata.baseHeadSha().equalsIgnoreCase(remoteHeadSha)) {
                changed = true;
            }
            boolean ancestor;
            try {
                ancestor = runBranchSyncService.isAncestor(
                        run, repository, repositoryMetadata.baseHeadSha(), remoteHeadSha
                );
            } catch (RuntimeException ex) {
                logTakeoverRepositoryStageFailure("ancestry_check", run, gate, repository.alias(), ex);
                throw new TakeoverRepositoryFetchException(
                        repository.alias(),
                        "takeover_ancestry_check_failed",
                        "Repository ancestry check failed",
                        fetchedCompletions
                );
            }
            if (!ancestor) {
                throw new TakeoverRepositoryConflictException(
                        repository.alias(),
                        "takeover_branch_diverged",
                        "Takeover branch diverged from the stored baseline head",
                        fetchedCompletions
                );
            }
            pendingResets.add(new TakeoverRepositoryReset(
                    repository,
                    repositoryMetadata.branch(),
                    repositoryMetadata.remoteName(),
                    repositoryMetadata.baseHeadSha(),
                    remoteHeadSha
            ));
        }
        if (!changed && !command.allowUnchangedTakeover()) {
            throw new TakeoverRepositoryConflictException(
                    null,
                    "takeover_branch_unchanged",
                    "Takeover branch has no new commits to continue",
                    fetchedCompletions
            );
        }
        for (TakeoverRepositoryReset reset : pendingResets) {
            try {
                if (command.completionMode().approvesGate()
                        && gateApproveCommitService.reusableApprovalHeadOnBase(
                                run,
                                gate,
                                reset.repository(),
                                reset.commitSha()
                        ).isPresent()) {
                    continue;
                }
                runBranchSyncService.resetWorkBranchToCommit(
                        run,
                        reset.repository(),
                        reset.branch(),
                        reset.commitSha()
                );
            } catch (RuntimeException ex) {
                logTakeoverRepositoryStageFailure("reset", run, gate, reset.repository().alias(), ex);
                throw new TakeoverRepositoryFetchException(
                        reset.repository().alias(),
                        "takeover_repository_reset_failed",
                        "Repository reset failed",
                        fetchedCompletions
                );
            }
        }
        return List.copyOf(fetchedCompletions);
    }

    private Map<String, Object> repositoryStatePayload(TakeoverRepositoryState state) {
        return jsonPayloads.mapOf(
                "alias", state.alias(),
                "branch", state.branch(),
                "remote_name", state.remoteName(),
                "base_head_sha", state.baseHeadSha(),
                "snapshot_commit_sha", state.snapshotCommitSha()
        );
    }

    private Map<String, Object> completedTakeoverPayload(
            String existingPayloadJson,
            String comment,
            String completionMode,
            String actorId,
            String remoteHeadSha,
            List<TakeoverRepositoryCompletion> repositoryCompletions
    ) {
        Map<String, Object> payload = jsonPayloads.parseMap(existingPayloadJson);
        payload.put("takeover_completed_by", actorId);
        payload.put("takeover_completed_at", clockPort.now());
        payload.put("takeover_completion_mode", completionMode);
        payload.put("takeover_remote_head_sha", remoteHeadSha);
        payload.put("takeover_completed_repositories", repositoryCompletionPayloads(repositoryCompletions));
        if (TextUtil.trimToNull(comment) != null) {
            payload.put("takeover_complete_comment", TextUtil.trimToNull(comment));
        }
        return payload;
    }

    private TakeoverMetadata parseTakeoverMetadata(GateInstanceEntity gate) {
        Map<String, Object> payload = jsonPayloads.parseMap(gate.getPayloadJson());
        String branch = asString(payload.get("takeover_branch"));
        String baseHeadSha = asString(payload.get("takeover_base_head_sha"));
        String remoteName = asString(payload.get("takeover_remote_name"));
        String takeoverMode = normalizeTakeoverMode(asString(payload.get("takeover_mode")));
        if (branch == null || baseHeadSha == null || remoteName == null) {
            throw new ValidationException("Gate takeover payload is incomplete");
        }
        return new TakeoverMetadata(branch, baseHeadSha, remoteName, takeoverMode, parseTakeoverRepositories(payload));
    }

    private List<TakeoverRepositoryMetadata> parseTakeoverRepositories(Map<String, Object> payload) {
        Object rawRepositories = payload.get("takeover_repositories");
        if (!(rawRepositories instanceof List<?> repositories)) {
            return List.of();
        }
        List<TakeoverRepositoryMetadata> parsed = new ArrayList<>();
        java.util.Set<String> aliases = new java.util.HashSet<>();
        for (Object rawRepository : repositories) {
            if (!(rawRepository instanceof Map<?, ?> repository)) {
                continue;
            }
            String alias = asString(repository.get("alias"));
            String branch = asString(repository.get("branch"));
            String remoteName = asString(repository.get("remote_name"));
            String baseHeadSha = asString(repository.get("base_head_sha"));
            if (alias != null && branch != null && remoteName != null && baseHeadSha != null) {
                if (!aliases.add(alias)) {
                    throw new TakeoverMetadataValidationException(
                            alias,
                            "Duplicate takeover repository alias: " + alias
                    );
                }
                parsed.add(new TakeoverRepositoryMetadata(alias, branch, remoteName, baseHeadSha));
            }
        }
        return parsed;
    }

    private List<Map<String, Object>> repositoryCompletionPayloads(
            List<TakeoverRepositoryCompletion> repositoryCompletions
    ) {
        return repositoryCompletions.stream()
                .map(completion -> jsonPayloads.mapOf(
                        "alias", completion.alias(),
                        "branch", completion.branch(),
                        "remote_name", completion.remoteName(),
                        "remote_ref", completion.remoteName() + "/" + completion.branch(),
                        "takeover_base_head_sha", completion.baseHeadSha(),
                        "remote_head_sha", completion.remoteHeadSha(),
                        "final_remote_head_sha", completion.remoteHeadSha()
                ))
                .toList();
    }

    private boolean isIdeMode(String takeoverMode) {
        return "ide".equals(normalizeTakeoverMode(takeoverMode));
    }

    private String normalizeTakeoverMode(String takeoverMode) {
        return "local".equals(TextUtil.trimToNull(takeoverMode)) ? "local" : "ide";
    }

    private String asString(Object value) {
        if (value == null) {
            return null;
        }
        String normalized = TextUtil.trimToNull(String.valueOf(value));
        return normalized == null ? null : normalized;
    }

    private GateInstanceEntity getGate(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    // у очищенного рана takeover продолжал бы работу в несуществующем воркспейсе
    private void requireRunWorkspaceNotCleared(RunEntity run) {
        if (run.getClearedAt() != null) {
            throw new ConflictException(
                    "Run workspace was cleaned: run continuation is unavailable, restart the whole flow instead");
        }
    }

    private record GateContext(
            GateInstanceEntity gate,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution
    ) {}

    private record TakeoverMetadata(
            String branch,
            String baseHeadSha,
            String remoteName,
            String takeoverMode,
            List<TakeoverRepositoryMetadata> repositories
    ) {}

    private record TakeoverRepositoryState(
            String alias,
            String branch,
            String remoteName,
            String baseHeadSha,
            String snapshotCommitSha
    ) {}

    private record TakeoverRepositoryMetadata(
            String alias,
            String branch,
            String remoteName,
            String baseHeadSha
    ) {}

    private record TakeoverRepositoryReset(
            RunRepositoryWorkspace repository,
            String branch,
            String remoteName,
            String baseHeadSha,
            String commitSha
    ) {}

    private record TakeoverRepositoryCompletion(
            String alias,
            String branch,
            String remoteName,
            String baseHeadSha,
            String remoteHeadSha
    ) {}

    private interface TakeoverRepositoryException {
        String repositoryAlias();
        String errorCode();
        String safeMessage();
        List<TakeoverRepositoryCompletion> collectedCompletions();
    }

    private static final class TakeoverRepositoryFetchException extends IllegalStateException
            implements TakeoverRepositoryException {
        private final String repositoryAlias;
        private final String errorCode;
        private final String safeMessage;
        private final List<TakeoverRepositoryCompletion> collectedCompletions;

        private TakeoverRepositoryFetchException(
                String repositoryAlias,
                String errorCode,
                String safeMessage,
                List<TakeoverRepositoryCompletion> collectedCompletions
        ) {
            super(safeMessage);
            this.repositoryAlias = repositoryAlias;
            this.errorCode = errorCode;
            this.safeMessage = safeMessage;
            this.collectedCompletions = List.copyOf(collectedCompletions);
        }

        @Override
        public String repositoryAlias() {
            return repositoryAlias;
        }

        @Override
        public String errorCode() {
            return errorCode;
        }

        @Override
        public String safeMessage() {
            return safeMessage;
        }

        @Override
        public List<TakeoverRepositoryCompletion> collectedCompletions() {
            return collectedCompletions;
        }
    }

    private static final class TakeoverRepositoryConflictException extends ConflictException
            implements TakeoverRepositoryException {
        private final String repositoryAlias;
        private final String errorCode;
        private final List<TakeoverRepositoryCompletion> collectedCompletions;

        private TakeoverRepositoryConflictException(
                String repositoryAlias,
                String errorCode,
                String safeMessage,
                List<TakeoverRepositoryCompletion> collectedCompletions
        ) {
            super(safeMessage);
            this.repositoryAlias = repositoryAlias;
            this.errorCode = errorCode;
            this.collectedCompletions = List.copyOf(collectedCompletions);
        }

        @Override
        public String repositoryAlias() {
            return repositoryAlias;
        }

        @Override
        public String errorCode() {
            return errorCode;
        }

        @Override
        public String safeMessage() {
            return getMessage();
        }

        @Override
        public List<TakeoverRepositoryCompletion> collectedCompletions() {
            return collectedCompletions;
        }
    }

    private static final class TakeoverMetadataValidationException extends ValidationException {
        private final String repositoryAlias;

        private TakeoverMetadataValidationException(String repositoryAlias, String message) {
            super(message);
            this.repositoryAlias = repositoryAlias;
        }

        private String repositoryAlias() {
            return repositoryAlias;
        }
    }
}
