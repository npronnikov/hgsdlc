package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class HumanTakeoverService {
    private static final Logger log = LoggerFactory.getLogger(HumanTakeoverService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final RunBranchSyncService runBranchSyncService;
    private final RunStateTxService runStateTxService;
    private final GateTxService gateTxService;
    private final GateApproveCommitService gateApproveCommitService;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateTransitionService gateTransitionService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunScopeSnapshotService runScopeSnapshotService;
    private final IdentityPort identityPort;
    private final ClockPort clockPort;
    private final ConcurrentMap<UUID, CompletionLock> completionLocks = new ConcurrentHashMap<>();

    public HumanTakeoverService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            GateDecisionPolicyService gateDecisionPolicyService,
            RunBranchSyncService runBranchSyncService,
            RunStateTxService runStateTxService,
            GateTxService gateTxService,
            GateApproveCommitService gateApproveCommitService,
            GateStepSummaryBuilder gateStepSummaryBuilder,
            GateTransitionService gateTransitionService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunScopeSnapshotService runScopeSnapshotService,
            IdentityPort identityPort,
            ClockPort clockPort
    ) {
        this.runRepository = runRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.runBranchSyncService = runBranchSyncService;
        this.runStateTxService = runStateTxService;
        this.gateTxService = gateTxService;
        this.gateApproveCommitService = gateApproveCommitService;
        this.gateStepSummaryBuilder = gateStepSummaryBuilder;
        this.gateTransitionService = gateTransitionService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.runScopeSnapshotService = runScopeSnapshotService;
        this.identityPort = identityPort;
        this.clockPort = clockPort;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult startTakeover(UUID gateId, StartTakeoverCommand command, User user) {
        GateContext ctx = loadContext(gateId, user, command.expectedGateVersion(), true);
        if (ctx.run().getStatus() != RunStatus.WAITING_GATE) {
            throw new ConflictException("Run is not waiting at a gate");
        }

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
        long takeoverExpectedGateVersion = gateTxService.persistReviewBaseline(
                ctx.gate().getId(),
                command.expectedGateVersion(),
                reviewBaselinePayload
        );
        List<TakeoverRepositoryState> repositoryStates = startRepositoryTakeover(
                ctx,
                command,
                user,
                takeoverMode,
                repositories
        );
        TakeoverRepositoryState primaryState = repositoryStates.getFirst();
        List<RunScopeChangeEntry> runScopeBaseline = runScopeSnapshotService.listRunScopeChanges(ctx.run());

        // Flip the run guard status (WAITING_GATE -> HUMAN_TAKEOVER) only after the gate is
        // recorded: each Tx step commits independently (REQUIRES_NEW), so keeping the guard flip
        // last means a failure in gate persistence leaves the run in WAITING_GATE and the whole
        // step stays cleanly retryable. The git side-effects above are idempotent for the same
        // reason (handoff snapshot is created only "if needed", push is idempotent).
        GateInstanceEntity updatedGate = gateTxService.startTakeover(
                ctx.run().getId(),
                ctx.gate().getId(),
                ctx.gate().getNodeExecutionId(),
                takeoverExpectedGateVersion,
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
                        runScopeBaseline
                )
        );
        runStateTxService.startHumanTakeover(ctx.run().getId());
        auditTxService.appendAudit(
                ctx.run().getId(),
                ctx.gate().getNodeExecutionId(),
                ctx.gate().getId(),
                AuditEvent.HUMAN_TAKEOVER_STARTED,
                ActorType.HUMAN,
                actorId,
                jsonPayloads.mapOf(
                        "takeover_branch", ctx.run().getWorkBranch(),
                        "takeover_base_head_sha", primaryState.baseHeadSha(),
                        "takeover_remote_name", "origin",
                        "takeover_mode", takeoverMode,
                        "takeover_snapshot_commit_sha", primaryState.snapshotCommitSha(),
                        "takeover_repositories", repositoryStates.stream()
                                .map(this::repositoryStatePayload)
                                .toList(),
                        "comment", TextUtil.trimToNull(command.comment())
                )
        );
        return new GateActionResult(updatedGate, getRun(ctx.run().getId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public GateActionResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user) {
        UUID runId = getGate(gateId).getRunId();
        CompletionLock completionLock = acquireCompletionLock(runId);
        try {
            return completeTakeoverLocked(gateId, command, user);
        } finally {
            releaseCompletionLock(runId, completionLock);
        }
    }

    private GateActionResult completeTakeoverLocked(UUID gateId, CompleteTakeoverCommand command, User user) {
        GateContext ctx = loadContext(gateId, user, command.expectedGateVersion(), false);
        if (ctx.run().getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Run is not in human takeover");
        }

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
        Map<String, Object> completionAuditPayload = jsonPayloads.mapOf(
                "takeover_branch", metadata.branch(),
                "takeover_base_head_sha", metadata.baseHeadSha(),
                "takeover_remote_head_sha", remoteHeadSha,
                "takeover_completed_repositories", repositoryCompletionPayloads(repositoryCompletions),
                "completion_mode", completionMode,
                "gate_status_after", approveGate ? "approved" : "awaiting_decision",
                "run_status_after", approveGate ? "running" : "waiting_gate",
                "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                "comment", TextUtil.trimToNull(command.comment())
        );
        if (!approveGate) {
            try {
                return runStateTxService.returnHumanTakeoverToGate(
                        ctx.run().getId(),
                        ctx.gate().getId(),
                        ctx.gate().getNodeExecutionId(),
                        command.expectedGateVersion(),
                        completedPayload,
                        actorId,
                        completionAuditPayload
                );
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
                    user == null ? null : user.getUsername()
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
            return runStateTxService.approveHumanTakeover(new RunStateTxService.HumanTakeoverApprovalCommand(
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
            ));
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

    private GateContext loadContext(UUID gateId, User user, Long expectedGateVersion, boolean start) {
        GateInstanceEntity gate = getGate(gateId);
        RunEntity run = getRun(gate.getRunId());
        if (start) {
            gateDecisionPolicyService.validateStartTakeoverGateState(gate, expectedGateVersion);
        } else {
            gateDecisionPolicyService.validateCompleteTakeoverGateState(gate, expectedGateVersion);
        }
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        gateDecisionPolicyService.enforceGateRole(node, user);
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
            List<RunScopeChangeEntry> runScopeBaseline
    ) {
        Map<String, Object> payload = new LinkedHashMap<>(existingPayload);
        payload.put("takeover_session_id", UUID.randomUUID().toString());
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
        payload.remove("takeover_session_id");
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
        List<TakeoverRepositoryState> states = new ArrayList<>();
        for (RunRepositoryWorkspace repository : repositories) {
            runBranchSyncService.configureLocalGitIdentity(ctx.run(), repository);
            String snapshotCommitSha = runBranchSyncService.createHandoffSnapshotCommitIfNeeded(
                    ctx.run(), repository, ctx.gate(), command.comment(), user == null ? null : user.getUsername()
            );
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

    /**
     * Completion coordinates Git and DB state in one backend JVM, matching the runtime scope
     * documented in docs/spec/execution/acp_runtime.md. Multi-instance deployment requires the
     * future DB lease/distributed lock described there.
     */
    private CompletionLock acquireCompletionLock(UUID runId) {
        CompletionLock holder = completionLocks.compute(runId, (ignored, existing) -> {
            CompletionLock selected = existing == null ? new CompletionLock() : existing;
            selected.references++;
            return selected;
        });
        holder.lock.lock();
        return holder;
    }

    private void releaseCompletionLock(UUID runId, CompletionLock holder) {
        holder.lock.unlock();
        completionLocks.computeIfPresent(runId, (ignored, existing) -> {
            if (existing != holder) {
                return existing;
            }
            existing.references--;
            return existing.references == 0 ? null : existing;
        });
    }

    private GateInstanceEntity getGate(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private record GateContext(
            GateInstanceEntity gate,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution
    ) {}

    private static final class CompletionLock {
        private final ReentrantLock lock = new ReentrantLock();
        private int references;
    }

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
