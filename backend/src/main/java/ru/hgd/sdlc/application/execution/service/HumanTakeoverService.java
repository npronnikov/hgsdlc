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
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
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
        runBranchSyncService.ensureOnWorkBranch(ctx.run());
        runBranchSyncService.configureLocalGitIdentity(ctx.run());
        String snapshotCommitSha = runBranchSyncService.createHandoffSnapshotCommitIfNeeded(
                ctx.run(), ctx.gate(), command.comment(), user == null ? null : user.getUsername()
        );
        if (isIdeMode(takeoverMode)) {
            runBranchSyncService.pushWorkBranch(ctx.run(), "origin");
        }
        String baseHeadSha = runBranchSyncService.resolveHead(ctx.run());

        // Flip the run guard status (WAITING_GATE -> HUMAN_TAKEOVER) only after the gate is
        // recorded: each Tx step commits independently (REQUIRES_NEW), so keeping the guard flip
        // last means a failure in gate persistence leaves the run in WAITING_GATE and the whole
        // step stays cleanly retryable. The git side-effects above are idempotent for the same
        // reason (handoff snapshot is created only "if needed", push is idempotent).
        GateInstanceEntity updatedGate = gateTxService.startTakeover(
                ctx.run().getId(),
                ctx.gate().getId(),
                ctx.gate().getNodeExecutionId(),
                takeoverPayload(
                        ctx.gate().getPayloadJson(),
                        ctx.run().getWorkBranch(),
                        baseHeadSha,
                        "origin",
                        actorId,
                        now,
                        snapshotCommitSha,
                        command.comment(),
                        takeoverMode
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
                        "takeover_base_head_sha", baseHeadSha,
                        "takeover_remote_name", "origin",
                        "takeover_mode", takeoverMode,
                        "takeover_snapshot_commit_sha", snapshotCommitSha,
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
                remoteHeadSha = runBranchSyncService.fetchBranch(ctx.run(), metadata.remoteName(), metadata.branch());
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

            try {
                if (command.expectedRemoteHeadSha() != null
                        && !command.expectedRemoteHeadSha().equalsIgnoreCase(remoteHeadSha)) {
                    throw new ConflictException("expected_remote_head_sha mismatch");
                }
                if (metadata.baseHeadSha().equalsIgnoreCase(remoteHeadSha) && !command.allowUnchangedTakeover()) {
                    throw new ConflictException("Takeover branch has no new commits to continue");
                }
                if (!runBranchSyncService.isAncestor(ctx.run(), metadata.baseHeadSha(), remoteHeadSha)) {
                    throw new ConflictException("Takeover branch diverged from the stored baseline head");
                }
                runBranchSyncService.resetWorkBranchToCommit(ctx.run(), metadata.branch(), remoteHeadSha);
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
                                "takeover_remote_head_sha", remoteHeadSha,
                                "error_message", ex.getMessage()
                        )
                );
                throw ex;
            }
        }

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
                completedTakeoverPayload(ctx.gate().getPayloadJson(), command.comment(), actorId, remoteHeadSha)
        );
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
        runStateTxService.completeHumanTakeover(ctx.run().getId());
        gateTransitionService.applyTransition(
                ctx.run(),
                null,
                updatedGate,
                ctx.node().getHandlerTransition(TransitionName.ON_APPROVE),
                TransitionName.ON_APPROVE
        );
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
            String existingPayloadJson,
            String branch,
            String baseHeadSha,
            String remoteName,
            String actorId,
            Instant startedAt,
            String snapshotCommitSha,
            String comment,
            String takeoverMode
    ) {
        Map<String, Object> payload = jsonPayloads.parseMap(existingPayloadJson);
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
        return payload;
    }

    private Map<String, Object> completedTakeoverPayload(String existingPayloadJson, String comment, String actorId, String remoteHeadSha) {
        Map<String, Object> payload = jsonPayloads.parseMap(existingPayloadJson);
        payload.put("takeover_completed_by", actorId);
        payload.put("takeover_completed_at", clockPort.now());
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
        return new TakeoverMetadata(branch, baseHeadSha, remoteName, takeoverMode);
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
            String takeoverMode
    ) {}
}
