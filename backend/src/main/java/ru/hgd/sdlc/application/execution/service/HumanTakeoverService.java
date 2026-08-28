package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class HumanTakeoverService {
    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final RunBranchSyncService runBranchSyncService;
    private final RunStateTxService runStateTxService;
    private final GateTxService gateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final GateApproveCommitService gateApproveCommitService;
    private final GateStepSummaryBuilder gateStepSummaryBuilder;
    private final GateTransitionService gateTransitionService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunScopeSnapshotService runScopeSnapshotService;
    private final IdentityPort identityPort;
    private final ClockPort clockPort;

    public HumanTakeoverService(
            ExecutionRunRepository runRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            GateDecisionPolicyService gateDecisionPolicyService,
            RunBranchSyncService runBranchSyncService,
            RunStateTxService runStateTxService,
            GateTxService gateTxService,
            NodeExecutionTxService nodeExecutionTxService,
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
        this.nodeExecutionTxService = nodeExecutionTxService;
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
        GateContext ctx = loadContext(gateId, user, command.expectedGateVersion(), false);
        if (ctx.run().getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Run is not in human takeover");
        }

        TakeoverMetadata metadata = parseTakeoverMetadata(ctx.gate());
        String actorId = identityPort.resolveActorId(user);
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
                        "expected_remote_head_sha", TextUtil.trimToNull(command.expectedRemoteHeadSha()),
                        "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                        "comment", TextUtil.trimToNull(command.comment())
                )
        );

        String remoteHeadSha = null;
        if (isIdeMode(metadata.takeoverMode())) {
            try {
                remoteHeadSha = fetchAndResetTakeoverRepositories(ctx.run(), metadata, command);
            } catch (ConflictException ex) {
                auditTxService.appendAudit(
                        ctx.run().getId(),
                        ctx.gate().getNodeExecutionId(),
                        ctx.gate().getId(),
                        AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED,
                        ActorType.HUMAN,
                        actorId,
                        jsonPayloads.mapOf(
                                "takeover_branch", metadata.branch(),
                                "takeover_base_head_sha", metadata.baseHeadSha(),
                                "takeover_remote_head_sha", remoteHeadSha,
                                "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                                "error_message", ex.getMessage()
                        )
                );
                throw ex;
            } catch (RuntimeException ex) {
                auditTxService.appendAudit(
                        ctx.run().getId(),
                        ctx.gate().getNodeExecutionId(),
                        ctx.gate().getId(),
                        AuditEvent.HUMAN_TAKEOVER_FETCH_FAILED,
                        ActorType.HUMAN,
                        actorId,
                        jsonPayloads.mapOf(
                                "takeover_branch", metadata.branch(),
                                "takeover_base_head_sha", metadata.baseHeadSha(),
                                "error_message", ex.getMessage()
                        )
                );
                throw ex;
            }
        }

        // RETURN_TO_GATE ends the session only: gate back to AWAITING_DECISION, run to WAITING_GATE.
        boolean approveGate = command.completionMode().approvesGate();
        if (approveGate) {
            List<GateApproveCommitService.RepositoryCommitResult> approveCommits = gateApproveCommitService.commitApproveRepositories(
                    ctx.run(),
                    ctx.gate(),
                    command.comment(),
                    user == null ? null : user.getUsername()
            );
            String approveCommitSha = approveCommits.stream()
                    .filter(result -> TextUtil.trimToNull(result.commitSha()) != null)
                    .map(GateApproveCommitService.RepositoryCommitResult::commitSha)
                    .findFirst()
                    .orElse(null);
            auditTxService.appendAudit(
                    ctx.run().getId(),
                    ctx.gate().getNodeExecutionId(),
                    ctx.gate().getId(),
                    "gate_approve_commit_created",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
                            "commit_sha", approveCommitSha,
                            "repositories", approveCommits.stream()
                                    .map(result -> jsonPayloads.mapOf(
                                            "alias", result.alias(),
                                            "status", result.status(),
                                            "commit_sha", result.commitSha()
                                    ))
                                    .toList()
                    )
            );
            auditTxService.appendAudit(
                    ctx.run().getId(),
                    ctx.gate().getNodeExecutionId(),
                    ctx.gate().getId(),
                    AuditEvent.GATE_APPROVED,
                    ActorType.HUMAN,
                    actorId,
                    jsonPayloads.mapOf(
                            "comment", TextUtil.trimToNull(command.comment()),
                            "reviewed_artifact_version_ids", java.util.List.of()
                    )
            );
        }

        // The workspace reset above is destructive but idempotent (reset --hard to the same
        // remote head), and it runs while the run is still HUMAN_TAKEOVER, so a failure there
        // leaves the step retryable. Commit the gate close and node success (both independent of
        // run status) before flipping the run guard status HUMAN_TAKEOVER -> RUNNING, so that a
        // failure in either of them also keeps the run retryable instead of stranding it RUNNING
        // with an un-advanced node.
        GateInstanceEntity updatedGate = gateTxService.completeTakeover(
                ctx.run().getId(),
                ctx.gate().getId(),
                ctx.gate().getNodeExecutionId(),
                completedTakeoverPayload(
                        ctx.gate().getPayloadJson(),
                        command.comment(),
                        command.completionMode().apiValue(),
                        actorId,
                        remoteHeadSha
                ),
                approveGate
        );
        if (approveGate) {
            nodeExecutionTxService.markNodeExecutionSucceeded(
                    ctx.run().getId(),
                    ctx.gate().getNodeExecutionId(),
                    ctx.gate().getNodeId(),
                    jsonPayloads.toJson(gateStepSummaryBuilder.buildGateApproveStepSummary(
                            ctx.node(),
                            ctx.execution(),
                            TextUtil.trimToNull(command.comment())
                    ))
            );
        }
        runStateTxService.completeHumanTakeover(ctx.run().getId(), approveGate);
        if (approveGate) {
            gateTransitionService.applyTransition(
                    ctx.run(),
                    null,
                    updatedGate,
                    ctx.node().getHandlerTransition(TransitionName.ON_APPROVE),
                    TransitionName.ON_APPROVE
            );
        }
        auditTxService.appendAudit(
                ctx.run().getId(),
                ctx.gate().getNodeExecutionId(),
                ctx.gate().getId(),
                AuditEvent.HUMAN_TAKEOVER_COMPLETED,
                ActorType.HUMAN,
                actorId,
                jsonPayloads.mapOf(
                        "takeover_branch", metadata.branch(),
                        "takeover_base_head_sha", metadata.baseHeadSha(),
                        "takeover_remote_head_sha", remoteHeadSha,
                        "allow_unchanged_takeover", command.allowUnchangedTakeover(),
                        "comment", TextUtil.trimToNull(command.comment())
                )
        );
        return new GateActionResult(updatedGate, getRun(ctx.run().getId()));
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

    private String fetchAndResetTakeoverRepositories(
            RunEntity run,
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
                    throw new ValidationException("Takeover metadata is missing for repository " + repository.alias());
                }
            }
        }
        String firstRemoteHeadSha = null;
        boolean changed = false;
        List<TakeoverRepositoryReset> pendingResets = new ArrayList<>();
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
            String remoteHeadSha = runBranchSyncService.fetchBranch(
                    run,
                    repository,
                    repositoryMetadata.remoteName(),
                    repositoryMetadata.branch()
            );
            if (firstRemoteHeadSha == null) {
                firstRemoteHeadSha = remoteHeadSha;
                if (command.expectedRemoteHeadSha() != null
                        && !command.expectedRemoteHeadSha().equalsIgnoreCase(remoteHeadSha)) {
                    throw new ConflictException("expected_remote_head_sha mismatch");
                }
            }
            if (!repositoryMetadata.baseHeadSha().equalsIgnoreCase(remoteHeadSha)) {
                changed = true;
            }
            if (!runBranchSyncService.isAncestor(run, repository, repositoryMetadata.baseHeadSha(), remoteHeadSha)) {
                throw new ConflictException("Takeover branch diverged from the stored baseline head");
            }
            pendingResets.add(new TakeoverRepositoryReset(repository, repositoryMetadata.branch(), remoteHeadSha));
        }
        if (!changed && !command.allowUnchangedTakeover()) {
            throw new ConflictException("Takeover branch has no new commits to continue");
        }
        for (TakeoverRepositoryReset reset : pendingResets) {
            runBranchSyncService.resetWorkBranchToCommit(
                    run,
                    reset.repository(),
                    reset.branch(),
                    reset.commitSha()
            );
        }
        return firstRemoteHeadSha;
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
            String remoteHeadSha
    ) {
        Map<String, Object> payload = jsonPayloads.parseMap(existingPayloadJson);
        payload.put("takeover_completed_by", actorId);
        payload.put("takeover_completed_at", clockPort.now());
        payload.put("takeover_completion_mode", completionMode);
        payload.put("takeover_remote_head_sha", remoteHeadSha);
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
        for (Object rawRepository : repositories) {
            if (!(rawRepository instanceof Map<?, ?> repository)) {
                continue;
            }
            String alias = asString(repository.get("alias"));
            String branch = asString(repository.get("branch"));
            String remoteName = asString(repository.get("remote_name"));
            String baseHeadSha = asString(repository.get("base_head_sha"));
            if (alias != null && branch != null && remoteName != null && baseHeadSha != null) {
                parsed.add(new TakeoverRepositoryMetadata(alias, branch, remoteName, baseHeadSha));
            }
        }
        return parsed;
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
            String commitSha
    ) {}
}
