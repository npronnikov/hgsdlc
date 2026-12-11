package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.domain.execution.RunStartFailure;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.OptimisticLockException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;

@Service
@RequiredArgsConstructor
public class RunStateTxService {
    private final ru.hgd.sdlc.application.execution.service.RunCreationGuard creationGuard;
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final AfterCommitHookDispatcher hookDispatcher;
    private final GateReviewOutcomeTxService reviewOutcomeTxService;
    private final ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService finalizationReceipts;
    private final HumanApprovalContract approvalContract;
    private final RunExternalGateBindingRepository externalGateBindingRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final RunRecoveryTxService recovery;
    private final RunNodeTransitionTxService nodeTransitions;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunStarted(UUID runId, Instant startedAt) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus() == RunStatus.CREATED) {
            externalGateBindingRepository.assertRunAdaptersAvailable(runId);
            run.setStatus(RunStatus.RUNNING);
            run.setStartedAt(startedAt);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            nodeTransitions.appendAuditInternal(runId, null, null, AuditEvent.RUN_STARTED, ActorType.SYSTEM, "runtime", Map.of());
        }
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunQueued(UUID runId, String reason) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus() != RunStatus.RUNNING) {
            return run;
        }
        Instant now = clockPort.now();
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedReason(TextUtil.trimToNull(reason));
        run.setQueuedAt(now);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(
                runId,
                null,
                null,
                AuditEvent.RUN_QUEUED,
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("reason", run.getQueuedReason())
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markRunResumed(UUID runId, long expectedEpoch, long expectedVersion, String expectedNodeId) {
        RunEntity run = RunStatusChangeLock.lockIfPresent(runRepository, runScheduleRepository, runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.QUEUED || run.getClearedAt() != null
                || run.getQueuedGateId() != null
                || run.getDebugContinuationEpoch() != expectedEpoch
                || run.getResourceVersion() != expectedVersion
                || !Objects.equals(run.getCurrentNodeId(), expectedNodeId)) {
            return false;
        }
        String queuedReason = run.getQueuedReason();
        Instant queuedAt = run.getQueuedAt();
        run.setStatus(RunStatus.RUNNING);
        run.setQueuedReason(null);
        run.setQueuedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(
                runId,
                null,
                null,
                AuditEvent.RUN_RESUMED,
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "queued_reason", queuedReason,
                        "queued_at", queuedAt == null ? null : queuedAt.toString()
                )
        );
        return true;
    }

    private void queueForExecutor(RunEntity run, Instant now) {
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedReason("executor_capacity");
        run.setQueuedAt(now);
        nodeTransitions.appendAuditInternal(run.getId(), null, null, AuditEvent.RUN_QUEUED,
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf("reason", run.getQueuedReason()));
    }

    public RunEntity cancelRun(UUID runId, String actorId) {
        return recovery.cancelRun(runId, actorId);
    }

    public void completeOwnedStop(RunEntity run, String workerId) {
        recovery.completeOwnedStop(run, workerId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void saveGateRunState(RunEntity run, GateInstanceEntity gate, String event,
                                          ActorType actorType, String actor, Map<String, Object> details) {
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(run.getId(), gate.getNodeExecutionId(), gate.getId(), event, actorType, actor, details);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveGateDecision(GateApprovalTransitionCommand command) {
        return approveGateDecision(command, GateDecisionExecution.human(command.actorId()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveGateDecision(GateApprovalTransitionCommand command, GateDecisionExecution actor) {
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = gateInstanceRepository.findByIdForUpdate(command.gateId())
                .orElseThrow(() -> new NotFoundException("Gate not found"));
        reviewOutcomeTxService.validateExecution(gate, run, actor, ru.hgd.sdlc.domain.execution.GateReviewVerdict.APPROVE);
        NodeExecutionEntity execution = getNodeExecution(command.runId(), command.nodeExecutionId());
        if (command.expectedGateKind() != GateKind.HUMAN_APPROVAL
                || !NodeKind.HUMAN_APPROVAL.equals(command.expectedNodeKind())
                || (!HumanApprovalContract.isAssigneePhase(command.expectedGateStatus())
                    && !(command.expectedGateStatus() == GateStatus.REVIEW_IN_PROGRESS && actor.cycleId() != null))) {
            throw new ConflictException("Gate is not awaiting human approval");
        }
        validateOrdinaryGateDecisionContext(
                command.runId(),
                command.gateId(),
                command.nodeExecutionId(),
                command.nodeId(),
                command.expectedGateVersion(),
                command.expectedGateStatus(),
                command.expectedGateKind(),
                command.expectedRunVersion(),
                command.expectedNodeExecutionVersion(),
                command.expectedNodeKind(),
                run,
                gate,
                execution,
                "approval"
        );
        if (TextUtil.trimToNull(command.transitionTargetNodeId()) == null) {
            throw new ConflictException("Approval transition target is missing");
        }

        return finishGateApproval(run, gate, execution, command, actor);
    }

    /** The caller has locked and verified the owner, Run, pending Gate and exact accepted command. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeAcceptedGateApproval(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            GateApprovalTransitionCommand command, GateDecisionExecution actor, String payload) {
        gate.setPayloadJson(payload);
        finishGateApproval(run, gate, execution, command, actor);
    }

    private GateActionResult finishGateApproval(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            GateApprovalTransitionCommand command, GateDecisionExecution actor) {
        try {
            Instant now = clockPort.now();
            gate.setStatus(GateStatus.APPROVED);
            gate.setClosedAt(now);
            gate.setPayloadJson(mergeDecisionPayload(gate, actor, jsonPayloads.mapOf(
                    "comment", command.comment(),
                    "reviewed_artifact_version_ids",
                    command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);

            execution.setStatus(NodeExecutionStatus.SUCCEEDED);
            execution.setFinishedAt(now);
            execution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(execution);

            nodeTransitions.appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    "gate_approve_commit_created", ActorType.SYSTEM, "runtime", command.approveCommitAuditPayload());
            nodeTransitions.appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    AuditEvent.GATE_APPROVED, actor.actorType(), actor.actorId(),
                    decisionAudit(actor, jsonPayloads.mapOf(
                            "comment", command.comment(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    )));
            nodeTransitions.appendAuditInternal(command.runId(), command.nodeExecutionId(), null,
                    "node_execution_succeeded", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));

            queueForExecutor(run, now);
            run.setCurrentNodeId(command.transitionTargetNodeId());
            run.setErrorCode(null);
            run.setErrorMessage(null);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            nodeTransitions.appendAuditInternal(command.runId(), null, command.gateId(),
                    "transition_applied", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "transition", TransitionName.ON_APPROVE,
                            "target_node_id", command.transitionTargetNodeId()
                    ));
            runRepository.flush();
            var result = new GateActionResult(gate, run);
            finalizationReceipts.completeFinalization(actor.receipt(), result);
            return result;
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate approval conflicted with another update");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult submitGateInputDecision(GateInputTransitionCommand command) {
        RunEntity run = runRepository.findByIdForUpdate(command.runId())
                .orElseThrow(() -> new NotFoundException("Run not found"));
        GateInstanceEntity gate = gateInstanceRepository.findByIdForUpdate(command.gateId())
                .orElseThrow(() -> new NotFoundException("Gate not found"));
        NodeExecutionEntity execution = getNodeExecution(command.runId(), command.nodeExecutionId());
        if (command.expectedGateStatus() != GateStatus.AWAITING_INPUT
                && command.expectedGateStatus() != GateStatus.FAILED_VALIDATION) {
            throw new ConflictException("Gate is not accepting input");
        }
        validateOrdinaryGateDecisionContext(
                command.runId(), command.gateId(), command.nodeExecutionId(), command.nodeId(),
                command.expectedGateVersion(), command.expectedGateStatus(), GateKind.HUMAN_INPUT,
                command.expectedRunVersion(), command.expectedNodeExecutionVersion(), NodeKind.HUMAN_INPUT,
                run, gate, execution, "input submission"
        );
        if (TextUtil.trimToNull(command.transitionTargetNodeId()) == null) {
            throw new ConflictException("Input submission transition target is missing");
        }
        try {
            var payload = jsonPayloads.parseMap(gate.getPayloadJson());
            payload.put("comment", command.comment());
            return completeGateInput(run, gate, execution, command.transitionTargetNodeId(), command.actorId(),
                    command.comment(), command.stepSummaryJson(), jsonPayloads.toJson(payload));
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate input submission conflicted with another update");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeAcceptedGateInput(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            String target, String actorId, String comment, String summary, String payload) {
        completeGateInput(run, gate, execution, target, actorId, comment, summary, payload);
    }

    private GateActionResult completeGateInput(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            String target, String actorId, String comment, String summary, String payload) {
        Instant now = clockPort.now();
        gate.setStatus(GateStatus.SUBMITTED);
        gate.setClosedAt(now);
        gate.setPayloadJson(payload);
        gateInstanceRepository.save(gate);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(now);
        execution.setStepSummaryJson(summary);
        nodeExecutionRepository.save(execution);
        queueForExecutor(run, now);
        run.setCurrentNodeId(target);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(run.getId(), execution.getId(), gate.getId(), AuditEvent.GATE_INPUT_SUBMITTED,
                ActorType.HUMAN, actorId, jsonPayloads.mapOf("comment", comment));
        nodeTransitions.appendAuditInternal(run.getId(), execution.getId(), null, "node_execution_succeeded", ActorType.SYSTEM,
                "runtime", Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));
        nodeTransitions.appendAuditInternal(run.getId(), null, gate.getId(), "transition_applied", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("transition", TransitionName.ON_SUBMIT, "target_node_id", target));
        runRepository.flush();
        return new GateActionResult(gate, run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity applyTransition(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String targetNodeId,
            String transitionLabel
    ) {
        return applyTransition(runId, nodeExecutionId, gateId, targetNodeId, transitionLabel, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity applyTransition(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String targetNodeId,
            String transitionLabel,
            Map<String, Object> payloadDetails
    ) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        return nodeTransitions.moveToNode(run, nodeExecutionId, gateId, targetNodeId, transitionLabel, payloadDetails, RunStatus.RUNNING);
    }

    public boolean skipOwnedHumanGate(RunWork work, GateKind kind) {
        return nodeTransitions.skipOwnedHumanGate(work, kind);
    }

    public boolean completeOwnedRevisit(RunWork work, RevisitDecision decision, String targetNodeKind,
            RevisitWorkspaceService.PreparedRevisit prepared, String stepSummaryJson) {
        return nodeTransitions.completeOwnedRevisit(work, decision, targetNodeKind, prepared, stepSummaryJson);
    }

    public boolean completeOwnedExternalGate(RunEntity run, RunWork work, String route, String targetNodeId,
            String summary, String errorCode, String errorMessage, RevisitDecision revisit,
            RevisitWorkspaceService.PreparedRevisit prepared) {
        return nodeTransitions.completeOwnedExternalGate(run, work, route, targetNodeId, summary, errorCode,
                errorMessage, revisit, prepared);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity applyPerAttemptRevisitTransition(UUID runId, long expectedRunVersion,
            UUID sourceExecutionId, UUID gateId, String targetNodeId, String sourceRoute,
            boolean keepChanges, String preAttemptSha, String checkpointRef,
            RevisitWorkspaceService.RevisitSelection selection, Map<String, Object> details) {
        RunEntity run = runRepository.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Run not found"));
        if (!run.usesPerAttemptCheckpoints() || run.getResourceVersion() != expectedRunVersion) {
            throw new ConflictException("Run changed during revisit");
        }
        nodeTransitions.validateAndExcludeReworkSelection(runId, targetNodeId, sourceExecutionId, selection,
                preAttemptSha, checkpointRef);
        return nodeTransitions.applyPreparedRevisit(run, sourceExecutionId, gateId, targetNodeId, sourceRoute, keepChanges,
                preAttemptSha, checkpointRef, selection, details, RunStatus.RUNNING);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public RunEntity preparePerAttemptRevisit(UUID runId, UUID sourceExecutionId) {
        RunEntity run = getRun(runId);
        NodeExecutionEntity source = getNodeExecution(runId, sourceExecutionId);
        boolean sourceReady = run.getStatus() == RunStatus.RUNNING
                || (run.getStatus() == RunStatus.WAITING_EXTERNAL_GATE
                        && NodeKind.EXTERNAL_GATE.equals(source.getNodeKind()));
        if (!run.usesPerAttemptCheckpoints() || !sourceReady
                || !Objects.equals(run.getCurrentNodeId(), source.getNodeId())
                || source.getStatus() != NodeExecutionStatus.SUCCEEDED
                || !Boolean.TRUE.equals(source.getCurrentLine())) {
            throw new ConflictException("Run or source execution changed before revisit");
        }
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public RunEntity preparePerAttemptRetry(UUID runId, UUID failedExecutionId) {
        RunEntity run = getRun(runId);
        NodeExecutionEntity failed = getNodeExecution(runId, failedExecutionId);
        if (!run.usesPerAttemptCheckpoints() || run.getStatus() != RunStatus.RUNNING
                || !Objects.equals(run.getCurrentNodeId(), failed.getNodeId())
                || failed.getStatus() != NodeExecutionStatus.FAILED
                || !Boolean.TRUE.equals(failed.getCurrentLine())) {
            throw new ConflictException("Run or failed execution changed before retry");
        }
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity applyPerAttemptRetryTransition(UUID runId, long expectedRunVersion,
            UUID failedExecutionId, String preAttemptSha, String checkpointRef) {
        RunEntity run = runRepository.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Run not found"));
        if (!run.usesPerAttemptCheckpoints() || run.getResourceVersion() != expectedRunVersion
                || run.getStatus() != RunStatus.RUNNING) {
            throw new ConflictException("Run changed during retry");
        }
        NodeExecutionEntity failed = getNodeExecution(runId, failedExecutionId);
        if (failed.getStatus() != NodeExecutionStatus.FAILED
                || !Boolean.TRUE.equals(failed.getCurrentLine())
                || !Objects.equals(run.getCurrentNodeId(), failed.getNodeId())
                || !Objects.equals(failed.getPreAttemptSha(), preAttemptSha)
                || !Objects.equals(failed.getCheckpointRef(), checkpointRef)) {
            throw new ConflictException("Failed execution changed during retry");
        }
        failed.setCurrentLine(false);
        nodeExecutionRepository.save(failed);
        runRepository.save(run);
        nodeTransitions.appendAuditInternal(runId, failedExecutionId, null, "transition_applied",
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                        "transition", "retry", "source_route", "retry",
                        "target_node_id", failed.getNodeId(),
                        "failed_execution_id", failedExecutionId,
                        "pre_attempt_sha", preAttemptSha, "checkpoint_ref", checkpointRef));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity commitGateReworkTransition(GateReworkTransitionCommand command) {
        return commitGateReworkTransition(command, GateDecisionExecution.human(command.actorId()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity commitGateReworkTransition(GateReworkTransitionCommand command, GateDecisionExecution actor) {
        return applyGateReworkTransition(command, actor);
    }

    /** Input Rework joins the gate lock held while its discussion and workspace are prepared. */
    @Transactional(propagation = Propagation.MANDATORY)
    public RunEntity commitInputGateReworkTransition(GateReworkTransitionCommand command, GateDecisionExecution actor) {
        return applyGateReworkTransition(command, actor);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public <T> T withInputGateLock(UUID runId, UUID gateId, java.util.function.Supplier<T> action) {
        // Match run -> gate ordering without loading a stale gate into this persistence context.
        runRepository.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Run not found"));
        var gate = gateInstanceRepository.findByIdForUpdate(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found"));
        if (gate.getGateKind() != GateKind.HUMAN_INPUT || !runId.equals(gate.getRunId())) {
            throw new ConflictException("Gate is not an input gate of this run");
        }
        return action.get();
    }

    private RunEntity applyGateReworkTransition(GateReworkTransitionCommand command, GateDecisionExecution actor) {
        RunEntity run = getRun(command.runId());
        if (run.usesPerAttemptCheckpoints()) {
            run = runRepository.findByIdForUpdate(command.runId())
                    .orElseThrow(() -> new NotFoundException("Run not found"));
        }
        GateInstanceEntity gate = gateInstanceRepository.findByIdForUpdate(command.gateId())
                .orElseThrow(() -> new NotFoundException("Gate not found"));
        reviewOutcomeTxService.validateExecution(gate, run, actor, ru.hgd.sdlc.domain.execution.GateReviewVerdict.REWORK);
        NodeExecutionEntity gateExecution = getNodeExecution(command.runId(), command.gateNodeExecutionId());
        validateOrdinaryGateDecisionContext(
                command.runId(),
                command.gateId(),
                command.gateNodeExecutionId(),
                command.sourceNodeId(),
                command.expectedGateVersion(),
                command.expectedGateStatus(),
                command.expectedGateKind(),
                command.expectedRunVersion(),
                command.expectedNodeExecutionVersion(),
                command.expectedNodeKind(),
                run,
                gate,
                gateExecution,
                "rework"
        );
        return finishGateRework(run, gate, gateExecution, command, actor);
    }

    /** The caller has locked and verified the owner, Run, pending Gate and exact accepted command. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeAcceptedGateRework(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity execution,
            GateReworkTransitionCommand command, GateDecisionExecution actor, String payload) {
        gate.setPayloadJson(payload);
        finishGateRework(run, gate, execution, command, actor);
    }

    private RunEntity finishGateRework(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity gateExecution,
            GateReworkTransitionCommand command, GateDecisionExecution actor) {
        List<UUID> invalidatedExecutionIds = command.invalidatedExecutionIds() == null
                ? List.of()
                : command.invalidatedExecutionIds();
        List<String> invalidatedNodeIds = command.invalidatedNodeIds() == null
                ? List.of()
                : command.invalidatedNodeIds();

        try {
            Instant now = clockPort.now();
            gate.setStatus(GateStatus.REWORK_REQUESTED);
            gate.setClosedAt(now);
            gate.setPayloadJson(mergeDecisionPayload(gate, actor, jsonPayloads.mapOf(
                    "mode", command.reworkMode(),
                    "comment", command.comment(),
                    "instruction", command.reworkInstruction(),
                    "session_policy_requested", command.sessionPolicyRequested(),
                    "session_policy_effective", command.sessionPolicyEffective(),
                    "reviewed_artifact_version_ids",
                    command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);
            Map<String, Object> revisitPayload = jsonPayloads.mapOf(
                    "source_node_id", command.sourceNodeId(),
                    "source_route", command.sourceRoute(),
                    "target_node_id", command.targetNodeId(),
                    "target_node_kind", command.targetNodeKind(),
                    "keep_changes", command.keepChanges(),
                    "session_policy", command.sessionPolicyEffective(),
                    "rework_instruction", command.reworkInstruction(),
                    "comment", command.comment(),
                    "pre_attempt_sha", command.preAttemptSha(),
                    "checkpoint_ref", command.checkpointRef(),
                    "invalidated_execution_ids", invalidatedExecutionIds,
                    "invalidated_node_ids", invalidatedNodeIds);
            if (run.usesPerAttemptCheckpoints()) {
                revisitPayload.put("target_execution_id", command.selection().targetExecutionId());
                revisitPayload.put("excluded_execution_ids", command.selection().excludedExecutionIds());
            }
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    AuditEvent.GATE_REWORK_REQUESTED,
                    actor.actorType(),
                    actor.actorId(),
                    decisionAudit(actor, jsonPayloads.mapOf(
                            "mode", command.reworkMode(),
                            "comment", command.comment(),
                            "instruction", command.reworkInstruction(),
                            "session_policy_requested", command.sessionPolicyRequested(),
                            "session_policy_effective", command.sessionPolicyEffective(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    ))
            );

            gateExecution.setStatus(NodeExecutionStatus.SUCCEEDED);
            gateExecution.setFinishedAt(now);
            gateExecution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(gateExecution);
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    null,
                    "node_execution_succeeded",
                    ActorType.SYSTEM,
                    "runtime",
                    Map.of("node_id", command.sourceNodeId(), "node_kind", gateExecution.getNodeKind())
            );

            if (run.usesPerAttemptCheckpoints()) {
                nodeTransitions.validateAndExcludeReworkSelection(command.runId(), command.targetNodeId(),
                        command.gateNodeExecutionId(), command.selection(), command.preAttemptSha(),
                        command.checkpointRef());
            } else {
                for (UUID invalidatedExecutionId : invalidatedExecutionIds) {
                    NodeExecutionEntity invalidatedExecution = getNodeExecution(command.runId(), invalidatedExecutionId);
                    invalidatedExecution.setPreAttemptSha(null);
                    invalidatedExecution.setCheckpointRef(null);
                    invalidatedExecution.setPreAttemptCreatedAt(null);
                    nodeExecutionRepository.save(invalidatedExecution);
                }
            }

            run.setCurrentNodeId(command.targetNodeId());
            queueForExecutor(run, now);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);

            if (!command.keepChanges() && command.preAttemptSha() != null) {
                if (run.usesPerAttemptCheckpoints()) {
                    nodeTransitions.appendPerAttemptRestoreAudit(command.runId(), command.gateId(),
                            command.targetNodeId(), command.selection());
                } else if (actor.receipt() != null) {
                    var raw = jsonPayloads.parseMap(gate.getPayloadJson()).get(ru.hgd.sdlc.application.execution.support.GateFinalizationIntent.PAYLOAD_KEY);
                    var intent = jsonPayloads.parse(jsonPayloads.toJson(raw), ru.hgd.sdlc.application.execution.support.GateFinalizationIntent.class);
                    nodeTransitions.appendAuditInternal(command.runId(), intent.checkpoint().executionId(), command.gateId(),
                            "revisit_workspace_restored", ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                                    "target_node_id", command.targetNodeId(), "repositories", intent.checkpoint().repositories().stream()
                                            .map(repository -> jsonPayloads.mapOf("alias", repository.alias(), "pre_attempt_sha", repository.commitSha(),
                                                    "checkpoint_ref", repository.checkpointRef(), "project_root", repository.projectRoot())).toList()));
                }
                nodeTransitions.appendAuditInternal(
                        command.runId(),
                        command.gateNodeExecutionId(),
                        command.gateId(),
                        "workspace_rollback_applied",
                        ActorType.SYSTEM,
                        "runtime",
                        jsonPayloads.mapOf(
                                "target_node_id", command.targetNodeId(),
                                "target_node_kind", command.targetNodeKind(),
                                "pre_attempt_sha", command.preAttemptSha(),
                                "checkpoint_ref", command.checkpointRef(),
                                "invalidated_execution_ids", invalidatedExecutionIds,
                                "invalidated_node_ids", invalidatedNodeIds
                        )
                );
            }

            Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("transition", command.sourceRoute());
            payload.put("source_node_id", command.sourceNodeId());
            payload.put("source_route", command.sourceRoute());
            payload.put("target_node_id", command.targetNodeId());
            payload.put("keep_changes", command.keepChanges());
            payload.put("session_policy", command.sessionPolicyEffective());
            payload.put("rework_instruction", command.reworkInstruction());
            payload.put("comment", command.comment());
            payload.put("pre_attempt_sha", command.preAttemptSha());
            payload.put("checkpoint_ref", command.checkpointRef());
            payload.put("invalidated_execution_ids", invalidatedExecutionIds);
            payload.put("invalidated_node_ids", invalidatedNodeIds);
            if (run.usesPerAttemptCheckpoints()) {
                payload.put("target_execution_id", command.selection().targetExecutionId());
                payload.put("excluded_execution_ids", command.selection().excludedExecutionIds());
            }
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    "transition_applied",
                    ActorType.SYSTEM,
                    "runtime",
                    payload
            );
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    "revisit_requested",
                    ActorType.SYSTEM,
                    "runtime",
                    revisitPayload
            );
            runRepository.flush();
            finalizationReceipts.completeFinalization(actor.receipt(), new GateActionResult(gate, run));
            return run;
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate rework conflicted with another update");
        }
    }

    private void validateOrdinaryGateDecisionContext(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            String nodeId,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            GateKind expectedGateKind,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            String expectedNodeKind,
            RunEntity run,
            GateInstanceEntity gate,
            NodeExecutionEntity execution,
            String decision
    ) {
        if (run.getClearedAt() != null) throw new ConflictException("Run workspace was cleaned");
        if (run.getStatus() != RunStatus.WAITING_GATE) {
            throw new ConflictException("Gate " + decision + " is allowed only for waiting-gate runs");
        }
        if (run.getResourceVersion() != expectedRunVersion) {
            throw new ConflictException("Run changed during gate " + decision);
        }
        if (!Objects.equals(gate.getRunId(), runId) || !Objects.equals(gate.getId(), gateId)) {
            throw new ConflictException("Gate does not belong to run");
        }
        if (gate.getGateKind() != expectedGateKind) {
            throw new ConflictException("Gate kind changed during gate " + decision);
        }
        if (gate.getResourceVersion() != expectedGateVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (gate.getStatus() != expectedGateStatus) {
            throw new ConflictException("Gate status changed during gate " + decision);
        }
        if (!Objects.equals(gate.getNodeExecutionId(), nodeExecutionId)
                || !Objects.equals(gate.getNodeId(), nodeId)) {
            throw new ConflictException("Gate decision context changed");
        }
        if (!Objects.equals(execution.getRunId(), runId)
                || !Objects.equals(execution.getNodeId(), nodeId)) {
            throw new ConflictException("Node execution does not belong to gate context");
        }
        if (!Objects.equals(run.getCurrentNodeId(), nodeId)) {
            throw new ConflictException("Run is not waiting at the gate node");
        }
        if (!Objects.equals(execution.getNodeKind(), expectedNodeKind)) {
            throw new ConflictException("Node kind changed during gate " + decision);
        }
        if (execution.getStatus() != NodeExecutionStatus.WAITING_GATE) {
            throw new ConflictException("Node execution is not waiting at gate");
        }
        if (execution.getResourceVersion() != expectedNodeExecutionVersion) {
            throw new ConflictException("Node execution changed during gate " + decision);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity completeRun(UUID runId, UUID executionId, String nodeId, RunStatus terminalStatus) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(clockPort.now());
        nodeExecutionRepository.save(execution);
        nodeTransitions.appendAuditInternal(
                runId,
                executionId,
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                Map.of("node_id", nodeId, "node_kind", execution.getNodeKind())
        );

        run.setStatus(terminalStatus);
        run.setFinishedAt(clockPort.now());
        run.setPublishErrorStep(null);
        if (terminalStatus == RunStatus.FAILED || terminalStatus == RunStatus.CANCELLED) {
            run.setPublishStatus(RunPublishStatus.SKIPPED);
        } else if (run.getPublishMode() == RunPublishMode.LOCAL) {
            run.setPublishStatus(RunPublishStatus.SUCCEEDED);
        }
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        String auditEventType = terminalStatus == RunStatus.FAILED ? AuditEvent.RUN_FAILED : AuditEvent.RUN_COMPLETED;
        nodeTransitions.appendAuditInternal(runId, executionId, null, auditEventType, ActorType.SYSTEM, "runtime",
                Map.of("terminal_status", terminalStatus.name().toLowerCase()));
        return run;
    }

    /** Records a failed Flow outcome under the owner lock held by the terminal attempt transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedTerminalFailure(RunWork work, UUID executionId) {
        completeRun(work.runId(), executionId, work.nodeId(), RunStatus.FAILED);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserveRunForManualAiRetry(UUID runId) {
        reserveManualRetry(getRun(runId));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunWork reserveOwnedManualRetry(RunWork work) {
        if (!workerQueue.lockForTransition(work, RunStatus.FAILED)) {
            throw new ConflictException("Run changed before manual retry");
        }
        var run = getRun(work.runId());
        reserveManualRetry(run);
        runRepository.flush();
        return new RunWork(work.runId(), work.workerId(), work.incarnationId(), run.getResourceVersion(),
                work.nodeId(), work.attemptId());
    }

    private void reserveManualRetry(RunEntity run) {
        if (run.getStatus() != RunStatus.FAILED || run.getExternalGateRetryReservedAt() != null) {
            throw new ConflictException("Run is unavailable for retry");
        }
        externalGateBindingRepository.assertRunAdaptersAvailable(run.getId());
        run.setExternalGateRetryReservedAt(clockPort.now());
        runRepository.save(run);
    }

    public void releaseRunRetryReservation(UUID runId) {
        recovery.releaseRunRetryReservation(runId);
    }

    public boolean releaseOwnedRetryReservation(RunWork work) {
        return recovery.releaseOwnedRetryReservation(work);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearStaleRetryReservations() {
        for (RunEntity run : runRepository.findByExternalGateRetryReservedAtIsNotNull()) {
            run.setExternalGateRetryReservedAt(null);
            runRepository.save(run);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetRunForManualAiRetry(
            UUID runId,
            String nodeId,
            String actorId,
            int previousAttemptNo,
            String errorCode
    ) {
        return resetRunForManualAiRetry(runId, nodeId, actorId, previousAttemptNo, errorCode, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetRunForManualAiRetry(
            UUID runId,
            String nodeId,
            String actorId,
            int previousAttemptNo,
            String errorCode,
            UUID failedExecutionId
    ) {
        return resetRunForManualRetry(getRun(runId), nodeId, actorId, previousAttemptNo, errorCode, failedExecutionId,
                RunStatus.RUNNING);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity queueOwnedManualRetry(RunWork reserved, String nodeId, String actorId, int previousAttemptNo,
            String errorCode, UUID failedExecutionId) {
        if (!workerQueue.lockForTransition(reserved, RunStatus.FAILED)) {
            throw new ConflictException("Run changed during manual retry");
        }
        var run = getRun(reserved.runId());
        if (run.getExternalGateRetryReservedAt() == null) {
            throw new ConflictException("The manual retry reservation no longer exists");
        }
        run.setQueuedAt(clockPort.now());
        run.setQueuedReason("manual_retry");
        return resetRunForManualRetry(run, nodeId, actorId, previousAttemptNo, errorCode, failedExecutionId, RunStatus.QUEUED);
    }

    private RunEntity resetRunForManualRetry(RunEntity run, String nodeId, String actorId, int previousAttemptNo,
            String errorCode, UUID failedExecutionId, RunStatus status) {
        UUID runId = run.getId();
        externalGateBindingRepository.assertRunAdaptersAvailable(runId);
        if (run.usesPerAttemptCheckpoints()) {
            if (failedExecutionId == null) {
                throw new ConflictException("Failed execution is required for per-attempt retry");
            }
            NodeExecutionEntity failed = getNodeExecution(runId, failedExecutionId);
            if (failed.getStatus() != NodeExecutionStatus.FAILED
                    || !Boolean.TRUE.equals(failed.getCurrentLine())
                    || !Objects.equals(failed.getNodeId(), nodeId)
                    || failed.getAttemptNo() != previousAttemptNo
                    || !Objects.equals(failed.getErrorCode(), errorCode)) {
                throw new ConflictException("Failed execution changed during manual retry");
            }
            failed.setCurrentLine(false);
            nodeExecutionRepository.save(failed);
        }
        run.setStatus(status);
        run.setCurrentNodeId(nodeId);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        run.setExternalGateRetryReservedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(
                runId,
                null,
                null,
                "run_retry_requested",
                ActorType.HUMAN,
                TextUtil.trimToNull(actorId) == null ? "runtime" : TextUtil.trimToNull(actorId),
                jsonPayloads.mapOf(
                        "reason", errorCode == null ? null : errorCode.toLowerCase(),
                        "node_id", nodeId,
                        "previous_attempt_no", previousAttemptNo,
                        "rollback_to_pre_attempt", true
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult startHumanTakeover(HumanTakeoverStartCommand command) {
        return startHumanTakeover(null, command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult startHumanTakeover(RunWork work, HumanTakeoverStartCommand command) {
        requireTakeoverFence(work, command.runId(), RunStatus.WAITING_GATE);
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
        NodeExecutionEntity execution = nodeExecutionRepository.findById(command.nodeExecutionId())
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + command.nodeExecutionId()));
        if (run.getStatus() != RunStatus.WAITING_GATE) {
            throw new ConflictException("Human takeover is allowed only for waiting-gate runs");
        }
        if (run.getResourceVersion() != command.expectedRunVersion()) {
            throw new ConflictException("Run changed during human takeover start");
        }
        if (!Objects.equals(gate.getRunId(), command.runId())) {
            throw new ConflictException("Gate does not belong to run");
        }
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ConflictException("Gate is not human approval");
        }
        if (gate.getResourceVersion() != command.expectedGateVersion()) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (!Objects.equals(gate.getNodeExecutionId(), command.nodeExecutionId())) {
            throw new ConflictException("Gate does not belong to node execution");
        }
        if (!Objects.equals(execution.getRunId(), command.runId())) {
            throw new ConflictException("Node execution does not belong to run");
        }
        if (!Objects.equals(gate.getNodeId(), execution.getNodeId())) {
            throw new ConflictException("Gate and node execution node mismatch");
        }
        if (!Objects.equals(run.getCurrentNodeId(), gate.getNodeId())) {
            throw new ConflictException("Run is not waiting at the gate node");
        }
        if (!NodeKind.HUMAN_APPROVAL.equals(execution.getNodeKind())) {
            throw new ConflictException("Node execution is not human approval");
        }
        if (execution.getStatus() != NodeExecutionStatus.WAITING_GATE) {
            throw new ConflictException("Node execution is not waiting at gate");
        }
        if (execution.getResourceVersion() != command.expectedNodeExecutionVersion()) {
            throw new ConflictException("Node execution changed during human takeover start");
        }

        try {
            Map<String, Object> takeoverPayload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
            // Replace session metadata, including fields omitted by the sanitized new session.
            // Keep the approval/review snapshot outside the takeover_ session namespace.
            takeoverPayload.keySet().removeIf(key -> key.startsWith("takeover_"));
            takeoverPayload.putAll(command.takeoverPayload());
            takeoverPayload.put("takeover", Map.of("origin_approval_phase", gate.getStatus().name()));
            String takeoverPayloadJson = jsonPayloads.toJson(takeoverPayload);
            if (!nodeExecutionRepository.incrementResourceVersion(
                    execution.getId(),
                    command.expectedNodeExecutionVersion()
            )) {
                throw new ConflictException("Node execution changed during human takeover start");
            }
            gate.setStatus(GateStatus.TAKEOVER_IN_PROGRESS);
            gate.setPayloadJson(takeoverPayloadJson);
            gateInstanceRepository.save(gate);

            run.setStatus(RunStatus.HUMAN_TAKEOVER);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            nodeTransitions.appendAuditInternal(
                    command.runId(),
                    command.nodeExecutionId(),
                    command.gateId(),
                    AuditEvent.HUMAN_TAKEOVER_STARTED,
                    ActorType.HUMAN,
                    command.actorId(),
                    command.auditPayload()
            );
            runRepository.flush();
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Human takeover start conflicted with another update");
        }
        return new GateActionResult(gate, run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity completeHumanTakeover(UUID runId, boolean resumeRun) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Human takeover completion is allowed only for takeover runs");
        }
        run.setStatus(resumeRun ? RunStatus.RUNNING : RunStatus.WAITING_GATE);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult returnHumanTakeoverToGate(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            Map<String, Object> completedPayload,
            String actorId,
            Map<String, Object> auditPayload
    ) {
        return returnHumanTakeoverToGate(null, runId, gateId, nodeExecutionId, expectedGateVersion, completedPayload,
                actorId, auditPayload);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult returnHumanTakeoverToGate(
            RunWork work,
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            Map<String, Object> completedPayload,
            String actorId,
            Map<String, Object> auditPayload
    ) {
        requireTakeoverFence(work, runId, RunStatus.HUMAN_TAKEOVER);
        RunEntity run = getRun(runId);
        GateInstanceEntity gate = getGate(gateId);
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + nodeExecutionId));
        validateHumanTakeoverCompletionContext(runId, nodeExecutionId, expectedGateVersion, run, gate, execution);
        GateStatus origin = approvalContract.takeoverOrigin(gate.getPayloadJson());
        Map<String, Object> restoredPayload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        restoredPayload.putAll(completedPayload);
        restoredPayload.put("takeover", Map.of("origin_approval_phase", origin.name()));
        gate.setStatus(origin);
        gate.setPayloadJson(jsonPayloads.toJson(restoredPayload));
        gate.setClosedAt(null);
        gateInstanceRepository.save(gate);

        run.setStatus(RunStatus.WAITING_GATE);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        nodeTransitions.appendAuditInternal(
                runId,
                nodeExecutionId,
                gateId,
                AuditEvent.HUMAN_TAKEOVER_COMPLETED,
                ActorType.HUMAN,
                actorId,
                auditPayload
        );
        flushTakeoverCompletion();
        hookDispatcher.dispatch(runId, WebhookEvent.GATE_WAITING);
        return new GateActionResult(gate, run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveHumanTakeover(HumanTakeoverApprovalCommand command) {
        return approveHumanTakeover(null, command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveHumanTakeover(RunWork work, HumanTakeoverApprovalCommand command) {
        requireTakeoverFence(work, command.runId(), RunStatus.HUMAN_TAKEOVER);
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
        NodeExecutionEntity execution = nodeExecutionRepository.findById(command.nodeExecutionId())
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + command.nodeExecutionId()));
        validateHumanTakeoverCompletionContext(
                command.runId(),
                command.nodeExecutionId(),
                command.expectedGateVersion(),
                run,
                gate,
                execution
        );
        if (TextUtil.trimToNull(command.transitionTargetNodeId()) == null) {
            throw new ConflictException("Approval transition target is missing");
        }

        Instant now = clockPort.now();
        gate.setStatus(GateStatus.APPROVED);
        Map<String, Object> completedPayload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        completedPayload.putAll(command.completedPayload());
        gate.setPayloadJson(jsonPayloads.toJson(completedPayload));
        gate.setClosedAt(now);
        gateInstanceRepository.save(gate);

        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(now);
        execution.setStepSummaryJson(command.stepSummaryJson());
        nodeExecutionRepository.save(execution);

        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                "gate_approve_commit_created",
                ActorType.SYSTEM,
                "runtime",
                command.approveCommitAuditPayload()
        );
        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                AuditEvent.GATE_APPROVED,
                ActorType.HUMAN,
                command.actorId(),
                command.gateApprovalAuditPayload()
        );
        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind())
        );

        queueForExecutor(run, now);
        run.setCurrentNodeId(command.transitionTargetNodeId());
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        nodeTransitions.appendAuditInternal(
                command.runId(),
                null,
                command.gateId(),
                "transition_applied",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "transition", TransitionName.ON_APPROVE,
                        "target_node_id", command.transitionTargetNodeId()
                )
        );
        nodeTransitions.appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                AuditEvent.HUMAN_TAKEOVER_COMPLETED,
                ActorType.HUMAN,
                command.actorId(),
                command.completionAuditPayload()
        );
        flushTakeoverCompletion();
        return new GateActionResult(gate, run);
    }

    private void requireTakeoverFence(RunWork work, UUID runId, RunStatus status) {
        if (work != null && (!work.runId().equals(runId) || !workerQueue.lockForTransition(work, status))) {
            throw new ConflictException("Run changed during human takeover");
        }
    }

    private void flushTakeoverCompletion() {
        try {
            runRepository.flush();
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Human takeover completion conflicted with another update");
        }
    }

    private void validateHumanTakeoverCompletionContext(
            UUID runId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            RunEntity run,
            GateInstanceEntity gate,
            NodeExecutionEntity execution
    ) {
        if (run.getStatus() != RunStatus.HUMAN_TAKEOVER) {
            throw new ConflictException("Human takeover completion is allowed only for takeover runs");
        }
        if (!Objects.equals(gate.getRunId(), runId)) {
            throw new ConflictException("Gate does not belong to run");
        }
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ConflictException("Gate is not human approval");
        }
        if (gate.getResourceVersion() != expectedGateVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (gate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS) {
            throw new ConflictException("Gate is not in takeover");
        }
        if (!Objects.equals(gate.getNodeExecutionId(), nodeExecutionId)) {
            throw new ConflictException("Gate does not belong to node execution");
        }
        if (!Objects.equals(execution.getRunId(), runId)) {
            throw new ConflictException("Node execution does not belong to run");
        }
        if (!Objects.equals(gate.getNodeId(), execution.getNodeId())) {
            throw new ConflictException("Gate and node execution node mismatch");
        }
        if (execution.getStatus() != NodeExecutionStatus.WAITING_GATE) {
            throw new ConflictException("Node execution is not waiting at gate");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunStartCrashed(UUID runId, String errorCode, String message) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if ((run.getStatus() != RunStatus.CREATED && run.getStatus() != RunStatus.RUNNING)
                || !nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId).isEmpty()) return run;
        RunStatus previous = run.getStatus();
        run.setStatus(RunStatus.CRASHED);
        run.setErrorCode(errorCode);
        run.setErrorMessage(message);
        run.setFinishedAt(clockPort.now());
        run.setPublishStatus(RunPublishStatus.SKIPPED);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(runId, null, null, AuditEvent.RUN_CRASHED, ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("previous_run_status", previous.name().toLowerCase(Locale.ROOT),
                        "error_code", errorCode, "reason", message));
        return run;
    }

    /** Benchmark's existing dispatcher owns retrying an unfinished candidate bootstrap. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reopenUnstartedBenchmark(UUID runId) {
        RunEntity run = runRepository.findByIdForUpdate(runId).orElseThrow();
        if (run.getLaunchSource() != RunLaunchSource.BENCHMARK || run.getStatus() != RunStatus.RUNNING
                || !nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId).isEmpty()) return;
        run.setStatus(RunStatus.CREATED);
        run.setStartedAt(null);
        runRepository.save(run);
    }

    public RunEntity markRunCrashed(UUID runId, String reason) {
        return recovery.markRunCrashed(runId, reason);
    }

    public RunEntity markExternalGateTransitionCrashed(UUID runId, UUID nodeExecutionId, String reason) {
        return nodeTransitions.markExternalGateTransitionCrashed(runId, nodeExecutionId, reason);
    }

    public RunEntity markExternalGateTransitionCrashed(RunEntity run, UUID nodeExecutionId, String reason) {
        return nodeTransitions.markExternalGateTransitionCrashed(run, nodeExecutionId, reason);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetCrashedRunForRecovery(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.CRASHED) {
            throw new ConflictException("Crash recovery is allowed only for crashed runs");
        }
        if (RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run start failed; create a new Run instead of recovery");
        }
        return recordCrashRecovery(run, actorId, RunStatus.RUNNING, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean queueRecoveredOwnedRun(RunWork work, RevisitCheckpoint checkpoint,
            String actorId) {
        var run = getRun(work.runId());
        if (run.getStatus() != RunStatus.CRASHED || run.getResourceVersion() != work.resourceVersion()) {
            return false;
        }
        creationGuard.check(run.getProjectId(), run.getTargetBranch(), run.isDebugMode(), run.getLaunchSource());
        if (!workerQueue.lockForTransition(work, RunStatus.CRASHED)) {
            return false;
        }
        if (run.getClearedAt() != null || run.isDebugMode() || RunStartFailure.isNonRecoverable(run.getErrorCode())) {
            throw new ConflictException("Run is unavailable for crash recovery");
        }
        var interrupted = Optional.ofNullable(work.attemptId())
                .flatMap(id -> nodeExecutionRepository.findByIdAndRunId(id, work.runId()))
                .filter(row -> row.getStatus() == NodeExecutionStatus.CRASHED
                        && Boolean.TRUE.equals(row.getCurrentLine()));
        if (checkpoint != null) {
            var attempt = interrupted.orElseThrow(() -> new ConflictException("Interrupted attempt changed during recovery"));
            if (!nodeTransitions.matchesCheckpoint(work, attempt, checkpoint)) {
                throw new ConflictException("Attempt checkpoint changed during recovery");
            }
        } else if (interrupted.filter(row -> NodeKind.AI.equals(row.getNodeKind())
                || NodeKind.COMMAND.equals(row.getNodeKind())).isPresent()) {
            throw new ConflictException("Interrupted attempt checkpoint is required");
        }
        interrupted.ifPresent(attempt -> {
            attempt.setCurrentLine(false);
            nodeExecutionRepository.save(attempt);
        });
        recordCrashRecovery(run, actorId, RunStatus.QUEUED, interrupted.map(NodeExecutionEntity::getId).orElse(null));
        return true;
    }

    private RunEntity recordCrashRecovery(RunEntity run, String actorId, RunStatus nextStatus, UUID interruptedAttempt) {
        externalGateBindingRepository.assertRunAdaptersAvailable(run.getId());
        run.setStatus(nextStatus);
        if (nextStatus == RunStatus.QUEUED) {
            run.setQueuedAt(clockPort.now());
            run.setQueuedReason(null);
        }
        run.setFinishedAt(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeTransitions.appendAuditInternal(
                run.getId(),
                interruptedAttempt,
                null,
                AuditEvent.RUN_CRASH_RECOVERY_REQUESTED,
                ActorType.HUMAN,
                TextUtil.trimToNull(actorId) == null ? "runtime" : TextUtil.trimToNull(actorId),
                jsonPayloads.mapOf(
                        "previous_status", RunStatus.CRASHED.name().toLowerCase(Locale.ROOT),
                        "resumed_node_id", run.getCurrentNodeId()
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity failRun(UUID runId, String errorCode, String message) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (!run.getStatus().isStoppingOrCancelled()) {
            nodeTransitions.recordRunFailure(run, null, null, errorCode, message, Map.of());
        }
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failClaimedClarification(UUID runId, UUID executionId, UUID gateId, long epoch) {
        RunEntity run = runRepository.findByIdForUpdate(runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.RUNNING || run.getDebugContinuationEpoch() != epoch) {
            return false;
        }
        NodeExecutionEntity execution = nodeExecutionRepository
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, run.getCurrentNodeId())
                .filter(latest -> executionId.equals(latest.getId())).orElse(null);
        if (execution == null) {
            return false;
        }

        String errorCode = "CLARIFICATION_CONTINUATION_FAILED";
        String message = "Could not continue the AI attempt after clarification";
        if (execution.getStatus() == NodeExecutionStatus.RUNNING) {
            execution.setStatus(NodeExecutionStatus.FAILED);
            execution.setErrorCode(errorCode);
            execution.setErrorMessage(message);
            execution.setFinishedAt(clockPort.now());
            nodeExecutionRepository.save(execution);
            nodeTransitions.appendAuditInternal(runId, executionId, gateId, AuditEvent.NODE_EXECUTION_FAILED,
                    ActorType.SYSTEM, "runtime", Map.of("error_code", errorCode, "error_message", message));
        }
        nodeTransitions.recordRunFailure(run, executionId, gateId, errorCode, message, Map.of());
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failNodeStart(UUID runId, String nodeId, long epoch) {
        RunEntity run = runRepository.findByIdForUpdate(runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.RUNNING || run.getDebugContinuationEpoch() != epoch
                || !Objects.equals(run.getCurrentNodeId(), nodeId)) {
            return false;
        }
        nodeTransitions.recordRunFailure(run, null, null, "NODE_EXECUTION_START_FAILED", "Could not create a node execution",
                Map.of("node_id", nodeId));
        return true;
    }

    private void syncScheduleLastRunStatus(RunEntity run) {
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private GateInstanceEntity getGate(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }

    private Map<String, Object> decisionAudit(GateDecisionExecution actor, Map<String, Object> details) {
        actor.appendAudit(details);
        return details;
    }

    private String mergeDecisionPayload(GateInstanceEntity gate, GateDecisionExecution actor, Map<String, Object> details) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        payload.putAll(decisionAudit(actor, details));
        return jsonPayloads.toJson(payload);
    }

    public record GateReworkTransitionCommand(
            UUID runId,
            UUID gateId,
            UUID gateNodeExecutionId,
            String sourceNodeId,
            String sourceRoute,
            String targetNodeId,
            String targetNodeKind,
            String actorId,
            String reworkMode,
            String comment,
            String reworkInstruction,
            boolean keepChanges,
            String sessionPolicyRequested,
            String sessionPolicyEffective,
            List<UUID> reviewedArtifactVersionIds,
            String stepSummaryJson,
            String preAttemptSha,
            String checkpointRef,
            List<UUID> invalidatedExecutionIds,
            List<String> invalidatedNodeIds,
            RevisitWorkspaceService.RevisitSelection selection,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            GateKind expectedGateKind,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            String expectedNodeKind
    ) {
    }

    public record GateInputTransitionCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            String nodeId,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            String actorId,
            String comment,
            String stepSummaryJson,
            String transitionTargetNodeId
    ) {
    }

    public record GateApprovalTransitionCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            String nodeId,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            GateKind expectedGateKind,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            String expectedNodeKind,
            String actorId,
            String comment,
            List<UUID> reviewedArtifactVersionIds,
            Map<String, Object> approveCommitAuditPayload,
            String stepSummaryJson,
            String transitionTargetNodeId
    ) {
    }

    public record HumanTakeoverApprovalCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            Map<String, Object> completedPayload,
            String actorId,
            Map<String, Object> gateApprovalAuditPayload,
            Map<String, Object> approveCommitAuditPayload,
            Map<String, Object> completionAuditPayload,
            String stepSummaryJson,
            String transitionTargetNodeId
    ) {
    }

    public record HumanTakeoverStartCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedGateVersion,
            long expectedRunVersion,
            long expectedNodeExecutionVersion,
            Map<String, Object> takeoverPayload,
            String actorId,
            Map<String, Object> auditPayload
    ) {
    }
}
