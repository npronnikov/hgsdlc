package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RunNodeTransitionTxService {
    private static final Logger log = LoggerFactory.getLogger(RunNodeTransitionTxService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunWorkerQueueRepository workerQueue;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final NotificationDispatch hookDispatcher;

    /** Publishes a validated AI or shell result and its ordinary Flow route together. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean completeOwnedNode(RunWork work, String route, String stepSummaryJson) {
        return completeOwnedNode(work, route, stepSummaryJson, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean skipOwnedHumanGate(RunWork work, GateKind kind) {
        String route = switch (kind) {
            case HUMAN_INPUT -> TransitionName.ON_SUBMIT;
            case HUMAN_APPROVAL -> TransitionName.ON_APPROVE;
            default -> throw new ConflictException("The Gate requires a different completion path");
        };
        return completeOwnedNode(work, route, null, kind.name().toLowerCase(java.util.Locale.ROOT));
    }

    private boolean completeOwnedNode(RunWork work, String route, String stepSummaryJson, String skippedGateKind) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return false;
        }
        var run = getRun(work.runId());
        var attempt = getNodeExecution(work.runId(), work.attemptId());
        if (attempt.getStatus() != NodeExecutionStatus.RUNNING) {
            return false;
        }
        boolean executable = NodeKind.AI.equals(attempt.getNodeKind()) || NodeKind.COMMAND.equals(attempt.getNodeKind());
        boolean matchingKind = skippedGateKind == null ? executable : skippedGateKind.equals(attempt.getNodeKind());
        if (!matchingKind) {
            throw new ConflictException("The assigned attempt requires a different completion path");
        }

        var flow = jsonPayloads.parse(run.getFlowSnapshotJson(), FlowModel.class);
        var node = flow.getNodes().stream().filter(candidate -> work.nodeId().equals(candidate.getId()))
                .findFirst().orElseThrow(() -> new ConflictException("Current node is absent from the Flow snapshot"));
        var handler = node.getHandler(route);
        String target = handler == null ? null : TextUtil.trimToNull(handler.getTransition());
        if (target == null || flow.getNodes().stream().noneMatch(candidate -> target.equals(candidate.getId()))) {
            throw new ConflictException("Attempt route does not lead to a node in the Flow snapshot");
        }
        boolean applyHandlerPolicies = NodeKind.AI.equals(attempt.getNodeKind()) || stepSummaryJson != null;
        if (applyHandlerPolicies && (TransitionName.ON_REWORK.equals(route) || handler.getKeepChanges() != null
                || handler.getSessionPolicy() != null)) {
            throw new ConflictException("Attempt route requires a prepared revisit");
        }
        Integer maxLoopCount = applyHandlerPolicies ? handler.getMaxLoopCount() : null;
        if (maxLoopCount != null && nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(
                run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED) >= maxLoopCount) {
            throw new ConflictException("Attempt route exceeded its loop limit");
        }

        if (skippedGateKind != null) {
            appendAuditInternal(run.getId(), attempt.getId(), null, "gate_auto_skipped", ActorType.SYSTEM,
                    "runtime", Map.of("node_id", node.getId(), "gate_kind", skippedGateKind,
                            "allowed_roles", node.getAllowedRoles() == null ? List.of() : node.getAllowedRoles()));
        }
        markOwnedAttemptSucceeded(attempt, stepSummaryJson);
        moveToNode(run, attempt.getId(), null, target, skippedGateKind == null ? route : "auto_" + route,
                null, RunStatus.QUEUED);
        return true;
    }

    private void markOwnedAttemptSucceeded(NodeExecutionEntity attempt, String stepSummaryJson) {
        attempt.setStatus(NodeExecutionStatus.SUCCEEDED);
        attempt.setFinishedAt(clockPort.now());
        attempt.setStepSummaryJson(stepSummaryJson);
        nodeExecutionRepository.save(attempt);
        appendAuditInternal(attempt.getRunId(), attempt.getId(), null, "node_execution_succeeded", ActorType.SYSTEM,
                "runtime", Map.of("node_id", attempt.getNodeId(), "node_kind", attempt.getNodeKind()));
    }

    /** Completes the owned source attempt and commits its prepared revisit as one transition. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean completeOwnedRevisit(RunWork work, RevisitDecision decision, String targetNodeKind,
            RevisitWorkspaceService.PreparedRevisit prepared, String stepSummaryJson) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return false;
        }
        var run = getRun(work.runId());
        var source = getNodeExecution(work.runId(), work.attemptId());
        boolean ai = NodeKind.AI.equals(source.getNodeKind());
        if (!run.usesPerAttemptCheckpoints() || source.getStatus() != NodeExecutionStatus.RUNNING
                || (!ai && !NodeKind.COMMAND.equals(source.getNodeKind()))
                || !work.nodeId().equals(decision.sourceNodeId())) {
            return false;
        }
        var flow = jsonPayloads.parse(run.getFlowSnapshotJson(), FlowModel.class);
        var node = flow.getNodes().stream().filter(candidate -> work.nodeId().equals(candidate.getId()))
                .findFirst().orElseThrow(() -> new ConflictException("Current node is absent from the Flow snapshot"));
        var handler = node.getHandler(decision.sourceRoute());
        if (handler == null || !decision.targetNodeId().equals(handler.getTransition())
                || (!TransitionName.ON_REWORK.equals(decision.sourceRoute()) && handler.getKeepChanges() == null
                        && handler.getSessionPolicy() == null)
                || decision.keepChanges() != !Boolean.FALSE.equals(handler.getKeepChanges())) {
            throw new ConflictException("Prepared revisit differs from the Flow snapshot");
        }
        String configuredPolicy = TextUtil.trimToNull(handler.getSessionPolicy());
        var policy = configuredPolicy == null ? ReworkSessionPolicy.NEW_SESSION
                : ReworkSessionPolicy.fromApiValue(configuredPolicy);
        if (decision.sessionPolicy() != policy) {
            throw new ConflictException("Prepared revisit session policy differs from the Flow snapshot");
        }
        Integer maxLoopCount = handler.getMaxLoopCount();
        if (maxLoopCount != null && nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(
                run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED) >= maxLoopCount) {
            throw new ConflictException("Attempt route exceeded its loop limit");
        }

        boolean selfRevisit = work.nodeId().equals(decision.targetNodeId());
        var selection = prepared.selection();
        if (selfRevisit && (selection == null || !source.getId().equals(selection.targetExecutionId()))) {
            throw new ConflictException("Self-revisit did not select the current attempt");
        }
        validateAndExcludeReworkSelection(run.getId(), decision.targetNodeId(), source.getId(), selection,
                prepared.preAttemptSha(), prepared.checkpointRef(),
                selfRevisit ? NodeExecutionStatus.RUNNING : NodeExecutionStatus.SUCCEEDED);
        markOwnedAttemptSucceeded(source, stepSummaryJson);
        if (ai) {
            appendAuditInternal(run.getId(), source.getId(), null, "ai_rework_requested", ActorType.SYSTEM,
                    "runtime", Map.of("node_id", source.getNodeId(), "handler", decision.sourceRoute(),
                            "transition", decision.targetNodeId()));
        }
        var effectivePolicy = policy;
        if (run.getAiSessionMode() == AiSessionMode.SHARED_RUN_SESSION) {
            if (configuredPolicy == null) {
                effectivePolicy = ReworkSessionPolicy.RESUME_PREVIOUS_SESSION;
            } else if (policy == ReworkSessionPolicy.NEW_SESSION) {
                run.setRunSessionId(null);
            }
        }
        applyPreparedRevisit(run, source.getId(), null, decision.targetNodeId(), decision.sourceRoute(),
                decision.keepChanges(), prepared.preAttemptSha(), prepared.checkpointRef(), selection,
                jsonPayloads.mapOf("source_node_id", decision.sourceNodeId(), "target_node_kind", targetNodeKind,
                        "session_policy", effectivePolicy.apiValue(), "rework_instruction", decision.reworkInstruction()),
                RunStatus.QUEUED);
        return true;
    }

    /** Applies a claimed callback in the caller's fenced external gate transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean completeOwnedExternalGate(RunEntity run, RunWork work, String route, String targetNodeId,
            String summary, String errorCode, String errorMessage, RevisitDecision revisit,
            RevisitWorkspaceService.PreparedRevisit prepared) {
        var source = getNodeExecution(work.runId(), work.attemptId());
        if (run.getStatus() != RunStatus.WAITING_EXTERNAL_GATE
                || source.getStatus() != NodeExecutionStatus.WAITING_EXTERNAL_GATE
                || !NodeKind.EXTERNAL_GATE.equals(source.getNodeKind())) {
            return false;
        }
        if (errorCode != null) {
            var payload = recordOwnedAttemptFailure(source, errorCode, errorMessage,
                    "external_gate_technical_failure", Map.of());
            if (targetNodeId == null) {
                recordRunFailure(run, source.getId(), null, errorCode, errorMessage, Map.of());
            } else {
                payload.put("failed_node_id", source.getNodeId());
                moveToNode(run, source.getId(), null, targetNodeId, TransitionName.IMPLICIT_FAILURE, payload,
                        RunStatus.QUEUED);
            }
            return true;
        }
        if (revisit != null) {
            validateAndExcludeReworkSelection(run.getId(), targetNodeId, source.getId(), prepared.selection(),
                    prepared.preAttemptSha(), prepared.checkpointRef());
        }
        markOwnedAttemptSucceeded(source, summary);
        if (revisit == null) {
            moveToNode(run, source.getId(), null, targetNodeId, route, Map.of(), RunStatus.QUEUED);
        } else {
            applyPreparedRevisit(run, source.getId(), null, targetNodeId, route, revisit.keepChanges(),
                    prepared.preAttemptSha(), prepared.checkpointRef(), prepared.selection(),
                    jsonPayloads.mapOf("source_node_id", source.getNodeId(), "session_policy",
                            revisit.sessionPolicy() == null ? null : revisit.sessionPolicy().apiValue()),
                    RunStatus.QUEUED);
        }
        return true;
    }

    /** Persists a final attempt failure after the caller has resolved its retry policy. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordOwnedNodeFailure(RunWork work, String errorCode, String message,
            String auditEvent, Map<String, Object> details) {
        return recordOwnedNodeFailure(work, errorCode, message, auditEvent, details, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordOwnedNodeFailure(RunWork work, String errorCode, String message,
            String auditEvent, Map<String, Object> details, RetryLimit exhausted) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return false;
        }
        var run = getRun(work.runId());
        var attempt = getNodeExecution(work.runId(), work.attemptId());
        if (attempt.getStatus() != NodeExecutionStatus.RUNNING) {
            return false;
        }

        var payload = recordOwnedAttemptFailure(attempt, errorCode, message, auditEvent, details);
        if (exhausted != null) {
            appendAuditInternal(run.getId(), attempt.getId(), null, AuditEvent.NODE_AUTO_RETRY_EXHAUSTED,
                    ActorType.SYSTEM, "runtime", retryAudit(attempt, errorCode, exhausted));
        }
        if (!"ACP_COMPLETION_STOP_UNCONFIRMED".equals(errorCode) && !"RETRY_PATH_FAILED".equals(errorCode)) {
            var flow = jsonPayloads.parse(run.getFlowSnapshotJson(), FlowModel.class);
            String failureNodeId = TextUtil.trimToNull(flow.getFailureNodeId());
            boolean hasFailureTerminal = failureNodeId != null && flow.getNodes().stream().anyMatch(node ->
                    failureNodeId.equals(node.getId()) && NodeKind.TERMINAL.equals(
                            TextUtil.normalize(node.getNodeKind() == null ? node.getType() : node.getNodeKind())));
            if (hasFailureTerminal) {
                payload.put("failed_node_id", attempt.getNodeId());
                moveToNode(run, attempt.getId(), null, failureNodeId, TransitionName.IMPLICIT_FAILURE,
                        payload, RunStatus.QUEUED);
                return true;
            }
        }
        recordRunFailure(run, attempt.getId(), null, errorCode, message, Map.of());
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean queueOwnedRetry(RunWork work, RevisitCheckpoint checkpoint,
            String errorCode, String message, String auditEvent, Map<String, Object> details, RetryLimit retry) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return false;
        }
        var run = getRun(work.runId());
        var attempt = getNodeExecution(work.runId(), work.attemptId());
        if (attempt.getStatus() != NodeExecutionStatus.RUNNING || !Boolean.TRUE.equals(attempt.getCurrentLine())
                || !matchesCheckpoint(work, attempt, checkpoint)) {
            throw new ConflictException("The restored checkpoint no longer matches the running attempt");
        }

        attempt.setCurrentLine(false);
        recordOwnedAttemptFailure(attempt, errorCode, message, auditEvent, details);
        var retryPayload = retryAudit(attempt, errorCode, retry);
        retryPayload.put("retry_no", retry.usedRetries() + 1);
        appendAuditInternal(run.getId(), attempt.getId(), null, AuditEvent.NODE_AUTO_RETRY_SCHEDULED,
                ActorType.SYSTEM, "runtime", retryPayload);
        var restored = jsonPayloads.mapOf("target_node_id", attempt.getNodeId(), "target_node_kind", attempt.getNodeKind(),
                "pre_attempt_sha", checkpoint.preAttemptSha(), "checkpoint_ref", checkpoint.checkpointRef(),
                "excluded_execution_ids", List.of(attempt.getId()));
        appendAuditInternal(run.getId(), attempt.getId(), null, "workspace_rollback_applied", ActorType.SYSTEM,
                "runtime", restored);
        restored.put("source_route", "retry");
        moveToNode(run, attempt.getId(), null, attempt.getNodeId(), "retry", restored, RunStatus.QUEUED);
        return true;
    }

    private Map<String, Object> recordOwnedAttemptFailure(NodeExecutionEntity attempt, String errorCode, String message,
            String auditEvent, Map<String, Object> details) {
        attempt.setStatus(NodeExecutionStatus.FAILED);
        attempt.setErrorCode(errorCode);
        attempt.setErrorMessage(message);
        attempt.setFinishedAt(clockPort.now());
        nodeExecutionRepository.save(attempt);
        var payload = new java.util.LinkedHashMap<>(details);
        payload.put("error_code", errorCode);
        payload.put("error_message", message);
        appendAuditInternal(attempt.getRunId(), attempt.getId(), null, auditEvent, ActorType.SYSTEM, "runtime", payload);
        return payload;
    }

    private Map<String, Object> retryAudit(NodeExecutionEntity attempt, String errorCode, RetryLimit retry) {
        return jsonPayloads.mapOf("node_id", attempt.getNodeId(), "error_code", errorCode,
                "attempts", retry.attempts(), "used_retries", retry.usedRetries());
    }

    public record RetryLimit(int attempts, int usedRetries) {}

    RunEntity moveToNode(RunEntity run, UUID nodeExecutionId, UUID gateId, String targetNodeId,
            String transitionLabel, Map<String, Object> payloadDetails, RunStatus nextStatus) {
        if (TransitionName.IMPLICIT_FAILURE.equals(transitionLabel)) {
            String errorCode = payloadDetails == null ? null : asString(payloadDetails.get("error_code"));
            String errorMessage = payloadDetails == null ? null : asString(payloadDetails.get("error_message"));
            run.setErrorCode(errorCode);
            run.setErrorMessage(errorMessage);
        }
        run.setCurrentNodeId(targetNodeId);
        run.setStatus(nextStatus);
        if (nextStatus == RunStatus.QUEUED) {
            run.setQueuedAt(clockPort.now());
            run.setQueuedReason(null);
        }
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("transition", transitionLabel);
        payload.put("target_node_id", targetNodeId);
        if (payloadDetails != null) {
            payload.putAll(payloadDetails);
        }
        appendAuditInternal(
                run.getId(),
                nodeExecutionId,
                gateId,
                "transition_applied",
                ActorType.SYSTEM,
                "runtime",
                payload
        );
        return run;
    }

    RunEntity applyPreparedRevisit(RunEntity run, UUID sourceExecutionId, UUID gateId,
            String targetNodeId, String sourceRoute, boolean keepChanges, String preAttemptSha, String checkpointRef,
            RevisitWorkspaceService.RevisitSelection selection, Map<String, Object> details, RunStatus nextStatus) {
        UUID runId = run.getId();
        if (!keepChanges) {
            appendPerAttemptRestoreAudit(runId, gateId, targetNodeId, selection);
            appendAuditInternal(runId, sourceExecutionId, gateId, "workspace_rollback_applied",
                    ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                            "target_node_id", targetNodeId,
                            "target_node_kind", details == null ? null : details.get("target_node_kind"),
                            "pre_attempt_sha", preAttemptSha, "checkpoint_ref", checkpointRef,
                            "target_execution_id", selection.targetExecutionId(),
                            "excluded_execution_ids", selection.excludedExecutionIds()));
        }
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        if (details != null) payload.putAll(details);
        payload.put("transition", sourceRoute);
        payload.put("source_route", sourceRoute);
        payload.put("target_node_id", targetNodeId);
        payload.put("keep_changes", keepChanges);
        payload.put("pre_attempt_sha", preAttemptSha);
        payload.put("checkpoint_ref", checkpointRef);
        payload.put("target_execution_id", selection.targetExecutionId());
        payload.put("excluded_execution_ids", selection.excludedExecutionIds());
        moveToNode(run, sourceExecutionId, gateId, targetNodeId, sourceRoute, payload, nextStatus);
        appendAuditInternal(runId, sourceExecutionId, gateId, "revisit_requested", ActorType.SYSTEM,
                "runtime", payload);
        return run;
    }

    void validateAndExcludeReworkSelection(UUID runId, String targetNodeId, UUID sourceExecutionId,
            RevisitWorkspaceService.RevisitSelection selection, String preAttemptSha, String checkpointRef) {
        validateAndExcludeReworkSelection(runId, targetNodeId, sourceExecutionId, selection, preAttemptSha,
                checkpointRef, NodeExecutionStatus.SUCCEEDED);
    }

    void validateAndExcludeReworkSelection(UUID runId, String targetNodeId, UUID sourceExecutionId,
            RevisitWorkspaceService.RevisitSelection selection, String preAttemptSha, String checkpointRef,
            NodeExecutionStatus expectedTargetStatus) {
        if (selection == null || selection.excludedExecutionIds().isEmpty()
                || !selection.excludedExecutionIds().getFirst().equals(selection.targetExecutionId())
                || !selection.excludedExecutionIds().contains(sourceExecutionId)) {
            throw new ConflictException("Revisit selection is incomplete");
        }
        NodeExecutionEntity target = getNodeExecution(runId, selection.targetExecutionId());
        if (!targetNodeId.equals(target.getNodeId()) || target.getStatus() != expectedTargetStatus
                || !Boolean.TRUE.equals(target.getCurrentLine())
                || target.getResourceVersion() != selection.targetVersion()
                || !Objects.equals(target.getPreAttemptSha(), preAttemptSha)
                || !Objects.equals(target.getCheckpointRef(), checkpointRef)) {
            throw new ConflictException("Revisit target changed after workspace preparation");
        }
        List<NodeExecutionEntity> excluded = nodeExecutionRepository.findByRunIdAndIdIn(
                runId, selection.excludedExecutionIds());
        if (excluded.size() != selection.excludedExecutionIds().size()
                || excluded.stream().anyMatch(execution -> !Boolean.TRUE.equals(execution.getCurrentLine()))) {
            throw new ConflictException("Revisit line changed after workspace preparation");
        }
        long sourceStartSequence = auditEventRepository
                .findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(
                        runId, "node_execution_started", sourceExecutionId)
                .map(AuditEventEntity::getSequenceNo)
                .orElseThrow(() -> new ConflictException("Revisit source start event is missing"));
        List<AuditEventEntity> laterStarts = auditEventRepository
                .findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(
                        runId, "node_execution_started", sourceStartSequence);
        List<UUID> laterIds = laterStarts.stream().map(AuditEventEntity::getNodeExecutionId)
                .filter(Objects::nonNull).distinct().toList();
        Map<UUID, NodeExecutionEntity> laterById = laterIds.isEmpty() ? Map.of()
                : nodeExecutionRepository.findByRunIdAndIdIn(runId, laterIds).stream()
                        .collect(Collectors.toMap(NodeExecutionEntity::getId, execution -> execution));
        for (AuditEventEntity event : laterStarts) {
            UUID executionId = event.getNodeExecutionId();
            NodeExecutionEntity later = executionId == null ? null : laterById.get(executionId);
            if (later == null) {
                throw new NotFoundException("Node execution not found: " + executionId);
            }
            if (Boolean.TRUE.equals(later.getCurrentLine())) {
                throw new ConflictException("Current line advanced after revisit preparation");
            }
        }
        for (NodeExecutionEntity execution : excluded) execution.setCurrentLine(false);
        nodeExecutionRepository.saveAll(excluded);
    }

    void appendPerAttemptRestoreAudit(UUID runId, UUID gateId,
            String targetNodeId, RevisitWorkspaceService.RevisitSelection selection) {
        if (selection.repositories().isEmpty()) {
            throw new ConflictException("Revisit repository restore evidence is missing");
        }
        appendAuditInternal(runId, selection.targetExecutionId(), gateId, "revisit_workspace_restored",
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                        "target_node_id", targetNodeId,
                        "repositories", selection.repositories().stream()
                                .map(repository -> jsonPayloads.mapOf(
                                        "alias", repository.alias(),
                                        "pre_attempt_sha", repository.commitSha(),
                                        "checkpoint_ref", repository.checkpointRef(),
                                        "project_root", repository.projectRoot())).toList()));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markExternalGateTransitionCrashed(UUID runId, UUID nodeExecutionId, String reason) {
        return markExternalGateTransitionCrashed(
                RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId), nodeExecutionId, reason);
    }

    /** Joins the already locked owner callback transition transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public RunEntity markExternalGateTransitionCrashed(RunEntity run, UUID nodeExecutionId, String reason) {
        if (run.getStatus() != RunStatus.WAITING_EXTERNAL_GATE) {
            return run;
        }
        run.setStatus(RunStatus.CRASHED);
        UUID runId = run.getId();
        run.setErrorCode("EXTERNAL_GATE_TRANSITION_INTERRUPTED");
        run.setErrorMessage(reason);
        run.setFinishedAt(clockPort.now());
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId).ifPresent(source -> {
            if (source.getStatus() == NodeExecutionStatus.WAITING_EXTERNAL_GATE) {
                source.setStatus(NodeExecutionStatus.CRASHED);
                source.setErrorCode("EXTERNAL_GATE_TRANSITION_INTERRUPTED");
                source.setErrorMessage(reason);
                source.setFinishedAt(clockPort.now());
                nodeExecutionRepository.save(source);
            }
        });
        appendAuditInternal(runId, nodeExecutionId, null, AuditEvent.RUN_CRASHED,
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                        "previous_run_status", RunStatus.WAITING_EXTERNAL_GATE.name().toLowerCase(Locale.ROOT),
                        "current_node_id", run.getCurrentNodeId(),
                        "error_code", run.getErrorCode(),
                        "reason", reason));
        return run;
    }

    boolean matchesCheckpoint(RunWork work, NodeExecutionEntity attempt,
            RevisitCheckpoint checkpoint) {
        return checkpoint.executionId().equals(attempt.getId()) && checkpoint.version() == attempt.getResourceVersion()
                && checkpoint.targetNodeId().equals(work.nodeId())
                && Objects.equals(checkpoint.preAttemptSha(), attempt.getPreAttemptSha())
                && Objects.equals(checkpoint.checkpointRef(), attempt.getCheckpointRef());
    }

    void recordRunFailure(RunEntity run, UUID executionId, UUID gateId, String errorCode, String message,
                                  Map<String, Object> details) {
        run.markExecutionFailed(errorCode, message, clockPort.now());
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        Map<String, Object> payload = new java.util.LinkedHashMap<>(Map.of("error_code", errorCode, "error_message", message));
        payload.putAll(details);
        appendAuditInternal(
                run.getId(),
                executionId,
                gateId,
                AuditEvent.RUN_FAILED,
                ActorType.SYSTEM,
                "runtime",
                payload
        );
    }

    AuditEventEntity appendAuditInternal(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String eventType,
            ActorType actorType,
            String actorId,
            Object payload
    ) {
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
                .eventType(eventType)
                .eventTime(clockPort.now())
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(payload == null ? null : jsonPayloads.toJson(payload))
                .build();
        AuditEventEntity saved = auditEventRepository.save(event);
        logAuditEvent(saved);
        WebhookEvent.fromAuditEvent(eventType)
                .ifPresent(webhookEvent -> hookDispatcher.dispatch(runId, webhookEvent));
        return saved;
    }

    private void logAuditEvent(AuditEventEntity event) {
        log.info(
                "runtime_event seq={} run_id={} event_type={} actor_type={} actor_id={} node_execution_id={} gate_id={} payload={}",
                event.getSequenceNo(),
                event.getRunId(),
                event.getEventType(),
                event.getActorType().name().toLowerCase(Locale.ROOT),
                event.getActorId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getPayloadJson() == null ? "{}" : TextUtil.truncate(event.getPayloadJson(), 16000)
        );
    }

    private void syncScheduleLastRunStatus(RunEntity run) {
        RunScheduleStatus.updateLastRunStatus(runScheduleRepository, run, clockPort);
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity completeRun(UUID runId, UUID executionId, String nodeId, RunStatus terminalStatus) {
        return completeRun(runId, executionId, nodeId, terminalStatus, null, null);
    }

    /**
     * @param failureCode    причина отказа, когда у запуска нет своего кода ошибки (маршрут on_timeout)
     * @param failureMessage её текст
     */
    public RunEntity completeRun(UUID runId, UUID executionId, String nodeId, RunStatus terminalStatus,
            String failureCode, String failureMessage) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus().isStoppingOrCancelled()) {
            return run;
        }
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(clockPort.now());
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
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
        boolean failed = terminalStatus == RunStatus.FAILED;
        String errorCode = failed ? run.getErrorCode() : null;
        String errorMessage = failed ? run.getErrorMessage() : null;
        if (errorCode == null) {
            errorCode = failureCode;
            errorMessage = failureMessage;
        }
        appendAuditInternal(runId, executionId, null, auditEventType, ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("terminal_status", terminalStatus.name().toLowerCase(),
                        "error_code", errorCode,
                        "error_message", errorMessage));
        return run;
    }

    /** Records a failed Flow outcome under the owner lock held by the terminal attempt transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedTerminalFailure(RunWork work, UUID executionId) {
        completeRun(work.runId(), executionId, work.nodeId(), RunStatus.FAILED);
    }

    /** То же с причиной отказа, взятой из события таймаута внешнего гейта (маршрут on_timeout). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedTerminalFailure(RunWork work, UUID executionId, String failureCode,
            String failureMessage) {
        completeRun(work.runId(), executionId, work.nodeId(), RunStatus.FAILED, failureCode, failureMessage);
    }

    private String asString(Object value) {
        if (value == null) {
            return null;
        }
        return String.valueOf(value);
    }
}
