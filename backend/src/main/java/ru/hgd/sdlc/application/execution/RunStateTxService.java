package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.OptimisticLockException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.PrCommitStrategy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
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
import java.util.UUID;

@Service
public class RunStateTxService {
    private static final Logger log = LoggerFactory.getLogger(RunStateTxService.class);
    private static final List<GateStatus> OPEN_GATE_STATUSES = List.of(
            GateStatus.AWAITING_INPUT,
            GateStatus.AWAITING_DECISION,
            GateStatus.TAKEOVER_IN_PROGRESS,
            GateStatus.FAILED_VALIDATION
    );

    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final AfterCommitHookDispatcher hookDispatcher;

    public RunStateTxService(
            ExecutionRunRepository runRepository,
            ExecutionRunScheduleRepository runScheduleRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionAuditEventRepository auditEventRepository,
            JsonPayloads jsonPayloads,
            ClockPort clockPort,
            AfterCommitHookDispatcher hookDispatcher
    ) {
        this.runRepository = runRepository;
        this.runScheduleRepository = runScheduleRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.auditEventRepository = auditEventRepository;
        this.jsonPayloads = jsonPayloads;
        this.clockPort = clockPort;
        this.hookDispatcher = hookDispatcher;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity createRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            String modelResolutionJson,
            RunLaunchSource launchSource,
            AiSessionMode aiSessionMode,
            String runSessionId,
            RunPublishMode publishMode,
            String workBranch,
            PrCommitStrategy prCommitStrategy,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String currentNodeId,
            String featureRequest,
            String contextFileManifestJson,
            String workspaceRoot,
            String createdBy,
            Instant createdAt,
            RunGateMode gateMode,
            boolean skipGates,
            boolean debugMode
    ) {
        return createRun(
                runId, projectId, targetBranch, flowCanonicalName, flowSnapshotJson, modelResolutionJson,
                launchSource, aiSessionMode, runSessionId, publishMode, workBranch, prCommitStrategy,
                publishStatus, pushStatus, prStatus, currentNodeId, featureRequest, null, null,
                contextFileManifestJson, workspaceRoot, createdBy, createdAt, gateMode, skipGates,
                debugMode, null, null
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity createRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            RunLaunchSource launchSource,
            AiSessionMode aiSessionMode,
            String runSessionId,
            RunPublishMode publishMode,
            String workBranch,
            PrCommitStrategy prCommitStrategy,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String currentNodeId,
            String featureRequest,
            String environmentJson,
            String contextFileManifestJson,
            String workspaceRoot,
            String createdBy,
            Instant createdAt,
            RunGateMode gateMode,
            boolean skipGates,
            boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor
    ) {
        return createRun(
                runId, projectId, targetBranch, flowCanonicalName, flowSnapshotJson, null,
                launchSource, aiSessionMode, runSessionId, publishMode, workBranch, prCommitStrategy,
                publishStatus, pushStatus, prStatus, currentNodeId, featureRequest, environmentJson, null,
                contextFileManifestJson, workspaceRoot, createdBy, createdAt, gateMode, skipGates,
                debugMode, scheduleId, scheduledFor
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity createRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            String modelResolutionJson,
            RunLaunchSource launchSource,
            AiSessionMode aiSessionMode,
            String runSessionId,
            RunPublishMode publishMode,
            String workBranch,
            PrCommitStrategy prCommitStrategy,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String currentNodeId,
            String featureRequest,
            String environmentJson,
            String launchParamsJson,
            String contextFileManifestJson,
            String workspaceRoot,
            String createdBy,
            Instant createdAt,
            RunGateMode gateMode,
            boolean skipGates,
            boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor
    ) {
        RunEntity entity = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch(targetBranch)
                .flowCanonicalName(flowCanonicalName)
                .flowSnapshotJson(flowSnapshotJson)
                .modelResolutionJson(modelResolutionJson)
                .launchSource(launchSource)
                .aiSessionMode(aiSessionMode)
                .runSessionId(runSessionId)
                .publishMode(publishMode)
                .workBranch(workBranch)
                .prCommitStrategy(prCommitStrategy)
                .publishStatus(publishStatus)
                .status(RunStatus.CREATED)
                .currentNodeId(currentNodeId)
                .featureRequest(featureRequest)
                .environmentJson(environmentJson)
                .launchParamsJson(launchParamsJson)
                .contextFileManifestJson(contextFileManifestJson)
                .workspaceRoot(workspaceRoot)
                .scheduleId(scheduleId)
                .scheduledFor(scheduledFor)
                .createdBy(createdBy)
                .createdAt(createdAt)
                .gateMode(gateMode)
                .skipGates(skipGates)
                .debugMode(debugMode)
                .build();
        runRepository.save(entity);
        appendAuditInternal(
                runId,
                null,
                null,
                "run_created",
                ActorType.HUMAN,
                createdBy,
                jsonPayloads.mapOf(
                        "project_id", projectId,
                        "target_branch", targetBranch,
                        "flow_canonical_name", flowCanonicalName,
                        "launch_source", launchSource == null ? null : launchSource.apiValue(),
                        "ai_session_mode", aiSessionMode == null ? null : aiSessionMode.apiValue(),
                        "run_session_id", runSessionId,
                        "publish_mode", publishMode == null ? null : publishMode.name().toLowerCase(Locale.ROOT),
                        "gate_mode", gateMode == null ? null : gateMode.name().toLowerCase(Locale.ROOT),
                        "work_branch", workBranch,
                        "pr_commit_strategy", prCommitStrategy == null ? null : prCommitStrategy.name().toLowerCase(Locale.ROOT)
                )
        );
        return entity;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity createRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            RunLaunchSource launchSource,
            AiSessionMode aiSessionMode,
            String runSessionId,
            RunPublishMode publishMode,
            String workBranch,
            PrCommitStrategy prCommitStrategy,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String currentNodeId,
            String featureRequest,
            String contextFileManifestJson,
            String workspaceRoot,
            String createdBy,
            Instant createdAt,
            RunGateMode gateMode,
            boolean skipGates,
            boolean debugMode
    ) {
        return createRun(
                runId,
                projectId,
                targetBranch,
                flowCanonicalName,
                flowSnapshotJson,
                null,
                launchSource,
                aiSessionMode,
                runSessionId,
                publishMode,
                workBranch,
                prCommitStrategy,
                publishStatus,
                pushStatus,
                prStatus,
                currentNodeId,
                featureRequest,
                null,
                null,
                contextFileManifestJson,
                workspaceRoot,
                createdBy,
                createdAt,
                gateMode,
                skipGates,
                debugMode,
                null,
                null
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity createRun(
            UUID runId,
            UUID projectId,
            String targetBranch,
            String flowCanonicalName,
            String flowSnapshotJson,
            RunLaunchSource launchSource,
            AiSessionMode aiSessionMode,
            String runSessionId,
            RunPublishMode publishMode,
            String workBranch,
            PrCommitStrategy prCommitStrategy,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String currentNodeId,
            String featureRequest,
            String contextFileManifestJson,
            String workspaceRoot,
            String createdBy,
            Instant createdAt,
            boolean skipGates,
            boolean debugMode
    ) {
        return createRun(
                runId,
                projectId,
                targetBranch,
                flowCanonicalName,
                flowSnapshotJson,
                null,
                launchSource,
                aiSessionMode,
                runSessionId,
                publishMode,
                workBranch,
                prCommitStrategy,
                publishStatus,
                pushStatus,
                prStatus,
                currentNodeId,
                featureRequest,
                null,
                null,
                contextFileManifestJson,
                workspaceRoot,
                createdBy,
                createdAt,
                skipGates ? RunGateMode.SKIP_ALL_GATES : RunGateMode.REQUIRE_ALL_GATES,
                skipGates,
                debugMode,
                null,
                null
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity updateMcpSnapshot(UUID runId, String mcpSnapshotJson) {
        RunEntity run = getRun(runId);
        run.setMcpSnapshotJson(mcpSnapshotJson);
        return runRepository.save(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunStarted(UUID runId, Instant startedAt) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CREATED) {
            run.setStatus(RunStatus.RUNNING);
            run.setStartedAt(startedAt);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            appendAuditInternal(runId, null, null, AuditEvent.RUN_STARTED, ActorType.SYSTEM, "runtime", Map.of());
        }
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunQueued(UUID runId, String reason) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.RUNNING) {
            return run;
        }
        Instant now = clockPort.now();
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedReason(TextUtil.trimToNull(reason));
        run.setQueuedAt(now);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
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
    public boolean markRunResumed(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.QUEUED) {
            return false;
        }
        String queuedReason = run.getQueuedReason();
        Instant queuedAt = run.getQueuedAt();
        run.setStatus(RunStatus.RUNNING);
        run.setQueuedReason(null);
        run.setQueuedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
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

    /**
     * Records the base HEAD SHA captured at workspace bootstrap (state of the work branch
     * before the first node runs). Idempotent: only set once, never overwritten, so re-entry
     * of {@code ensureWorkspacePrepared} keeps the original run baseline used for run-level diff.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordBaseHeadSha(UUID runId, String baseHeadSha) {
        String value = baseHeadSha == null ? null : baseHeadSha.trim();
        if (value == null || value.isEmpty()) {
            return;
        }
        RunEntity run = getRun(runId);
        if (run.getBaseHeadSha() != null) {
            return;
        }
        run.setBaseHeadSha(value);
        runRepository.save(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity cancelRun(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.FAILED || run.getStatus() == RunStatus.CANCELLED) {
            return run;
        }
        RunStatus fromStatus = run.getStatus();
        run.setStatus(RunStatus.CANCELLED);
        Instant now = clockPort.now();
        run.setFinishedAt(now);
        run.setPublishStatus(RunPublishStatus.SKIPPED);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, OPEN_GATE_STATUSES)
                .ifPresent(gate -> {
                    gate.setStatus(GateStatus.CANCELLED);
                    gate.setClosedAt(now);
                    gateInstanceRepository.save(gate);
                });

        List<NodeExecutionEntity> cancellableExecutions = nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                runId,
                List.of(NodeExecutionStatus.CREATED, NodeExecutionStatus.RUNNING, NodeExecutionStatus.WAITING_GATE)
        );
        for (NodeExecutionEntity execution : cancellableExecutions) {
            execution.setStatus(NodeExecutionStatus.CANCELLED);
            execution.setFinishedAt(now);
            nodeExecutionRepository.save(execution);
        }

        appendAuditInternal(runId, null, null, AuditEvent.RUN_CANCELLED, ActorType.HUMAN, actorId,
                jsonPayloads.mapOf("from_status", fromStatus.name().toLowerCase(Locale.ROOT)));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult approveGateDecision(GateApprovalTransitionCommand command) {
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
        NodeExecutionEntity execution = getNodeExecution(command.runId(), command.nodeExecutionId());
        if (command.expectedGateKind() != GateKind.HUMAN_APPROVAL
                || !NodeKind.HUMAN_APPROVAL.equals(command.expectedNodeKind())
                || command.expectedGateStatus() != GateStatus.AWAITING_DECISION) {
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

        try {
            Instant now = clockPort.now();
            gate.setStatus(GateStatus.APPROVED);
            gate.setClosedAt(now);
            gate.setPayloadJson(jsonPayloads.toJson(jsonPayloads.mapOf(
                    "comment", command.comment(),
                    "reviewed_artifact_version_ids",
                    command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);

            execution.setStatus(NodeExecutionStatus.SUCCEEDED);
            execution.setFinishedAt(now);
            execution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(execution);

            appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    "gate_approve_commit_created", ActorType.SYSTEM, "runtime", command.approveCommitAuditPayload());
            appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    AuditEvent.GATE_APPROVED, ActorType.HUMAN, command.actorId(),
                    jsonPayloads.mapOf(
                            "comment", command.comment(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    ));
            appendAuditInternal(command.runId(), command.nodeExecutionId(), null,
                    "node_execution_succeeded", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));

            run.setStatus(RunStatus.RUNNING);
            run.setCurrentNodeId(command.transitionTargetNodeId());
            run.setErrorCode(null);
            run.setErrorMessage(null);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            appendAuditInternal(command.runId(), null, command.gateId(),
                    "transition_applied", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "transition", TransitionName.ON_APPROVE,
                            "target_node_id", command.transitionTargetNodeId()
                    ));
            runRepository.flush();
            return new GateActionResult(gate, run);
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate approval conflicted with another update");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateActionResult submitGateInputDecision(GateInputTransitionCommand command) {
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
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
            Instant now = clockPort.now();
            gate.setStatus(GateStatus.SUBMITTED);
            gate.setClosedAt(now);
            gate.setPayloadJson(jsonPayloads.toJson(jsonPayloads.mapOf("comment", command.comment())));
            gateInstanceRepository.save(gate);
            execution.setStatus(NodeExecutionStatus.SUCCEEDED);
            execution.setFinishedAt(now);
            execution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(execution);
            run.setStatus(RunStatus.RUNNING);
            run.setCurrentNodeId(command.transitionTargetNodeId());
            runRepository.save(run);
            syncScheduleLastRunStatus(run);
            appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    AuditEvent.GATE_INPUT_SUBMITTED, ActorType.HUMAN, command.actorId(),
                    jsonPayloads.mapOf("comment", command.comment()));
            appendAuditInternal(command.runId(), command.nodeExecutionId(), null,
                    "node_execution_succeeded", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));
            appendAuditInternal(command.runId(), null, command.gateId(),
                    "transition_applied", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf("transition", TransitionName.ON_SUBMIT,
                            "target_node_id", command.transitionTargetNodeId()));
            runRepository.flush();
            return new GateActionResult(gate, run);
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate input submission conflicted with another update");
        }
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
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED) {
            return run;
        }
        if (TransitionName.IMPLICIT_FAILURE.equals(transitionLabel)) {
            String errorCode = payloadDetails == null ? null : asString(payloadDetails.get("error_code"));
            String errorMessage = payloadDetails == null ? null : asString(payloadDetails.get("error_message"));
            run.setErrorCode(errorCode);
            run.setErrorMessage(errorMessage);
        }
        run.setCurrentNodeId(targetNodeId);
        run.setStatus(RunStatus.RUNNING);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("transition", transitionLabel);
        payload.put("target_node_id", targetNodeId);
        if (payloadDetails != null) {
            payload.putAll(payloadDetails);
        }
        appendAuditInternal(
                runId,
                nodeExecutionId,
                gateId,
                "transition_applied",
                ActorType.SYSTEM,
                "runtime",
                payload
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity commitGateReworkTransition(GateReworkTransitionCommand command) {
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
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
            gate.setPayloadJson(jsonPayloads.toJson(jsonPayloads.mapOf(
                    "mode", command.reworkMode(),
                    "comment", command.comment(),
                    "instruction", command.reworkInstruction(),
                    "session_policy_requested", command.sessionPolicyRequested(),
                    "session_policy_effective", command.sessionPolicyEffective(),
                    "reviewed_artifact_version_ids",
                    command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);
            appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    AuditEvent.GATE_REWORK_REQUESTED,
                    ActorType.HUMAN,
                    command.actorId(),
                    jsonPayloads.mapOf(
                            "mode", command.reworkMode(),
                            "comment", command.comment(),
                            "instruction", command.reworkInstruction(),
                            "session_policy_requested", command.sessionPolicyRequested(),
                            "session_policy_effective", command.sessionPolicyEffective(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    )
            );

            gateExecution.setStatus(NodeExecutionStatus.SUCCEEDED);
            gateExecution.setFinishedAt(now);
            gateExecution.setStepSummaryJson(command.stepSummaryJson());
            nodeExecutionRepository.save(gateExecution);
            appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    null,
                    "node_execution_succeeded",
                    ActorType.SYSTEM,
                    "runtime",
                    Map.of("node_id", command.sourceNodeId(), "node_kind", gateExecution.getNodeKind())
            );

            for (UUID invalidatedExecutionId : invalidatedExecutionIds) {
                NodeExecutionEntity invalidatedExecution = getNodeExecution(command.runId(), invalidatedExecutionId);
                invalidatedExecution.setPreAttemptSha(null);
                invalidatedExecution.setCheckpointRef(null);
                invalidatedExecution.setPreAttemptCreatedAt(null);
                nodeExecutionRepository.save(invalidatedExecution);
            }

            run.setCurrentNodeId(command.targetNodeId());
            run.setStatus(RunStatus.RUNNING);
            runRepository.save(run);
            syncScheduleLastRunStatus(run);

            if (!command.keepChanges() && command.preAttemptSha() != null) {
                appendAuditInternal(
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
            appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    "transition_applied",
                    ActorType.SYSTEM,
                    "runtime",
                    payload
            );
            appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    command.gateId(),
                    "revisit_requested",
                    ActorType.SYSTEM,
                    "runtime",
                    jsonPayloads.mapOf(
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
                            "invalidated_node_ids", invalidatedNodeIds
                    )
            );
            runRepository.flush();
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
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED) {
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
        appendAuditInternal(runId, executionId, null, auditEventType, ActorType.SYSTEM, "runtime",
                Map.of("terminal_status", terminalStatus.name().toLowerCase()));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetRunForManualAiRetry(
            UUID runId,
            String nodeId,
            String actorId,
            int previousAttemptNo,
            String errorCode
    ) {
        RunEntity run = getRun(runId);
        run.setStatus(RunStatus.RUNNING);
        run.setCurrentNodeId(nodeId);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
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
        if (gate.getStatus() != GateStatus.AWAITING_DECISION) {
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
            String takeoverPayloadJson = jsonPayloads.toJson(command.takeoverPayload());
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
            appendAuditInternal(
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
        RunEntity run = getRun(runId);
        GateInstanceEntity gate = getGate(gateId);
        NodeExecutionEntity execution = nodeExecutionRepository.findById(nodeExecutionId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + nodeExecutionId));
        validateHumanTakeoverCompletionContext(runId, nodeExecutionId, expectedGateVersion, run, gate, execution);
        gate.setStatus(GateStatus.AWAITING_DECISION);
        gate.setPayloadJson(jsonPayloads.toJson(completedPayload));
        gate.setClosedAt(null);
        gateInstanceRepository.save(gate);

        run.setStatus(RunStatus.WAITING_GATE);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        appendAuditInternal(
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
        gate.setPayloadJson(jsonPayloads.toJson(command.completedPayload()));
        gate.setClosedAt(now);
        gateInstanceRepository.save(gate);

        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(now);
        execution.setStepSummaryJson(command.stepSummaryJson());
        nodeExecutionRepository.save(execution);

        appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                "gate_approve_commit_created",
                ActorType.SYSTEM,
                "runtime",
                command.approveCommitAuditPayload()
        );
        appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                command.gateId(),
                AuditEvent.GATE_APPROVED,
                ActorType.HUMAN,
                command.actorId(),
                command.gateApprovalAuditPayload()
        );
        appendAuditInternal(
                command.runId(),
                command.nodeExecutionId(),
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind())
        );

        run.setStatus(RunStatus.RUNNING);
        run.setCurrentNodeId(command.transitionTargetNodeId());
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        appendAuditInternal(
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
        appendAuditInternal(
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
    public RunEntity markRunCrashed(UUID runId, String reason) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.RUNNING) {
            return run;
        }

        Instant now = clockPort.now();
        run.setStatus(RunStatus.CRASHED);
        run.setErrorCode("RUNTIME_CRASHED");
        run.setErrorMessage("Run crashed after backend restart reconciliation; manual recovery is required");
        run.setFinishedAt(now);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        NodeExecutionEntity crashedExecution = nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                        runId,
                        List.of(NodeExecutionStatus.CREATED, NodeExecutionStatus.RUNNING)
                ).stream()
                .findFirst()
                .map(execution -> {
                    execution.setStatus(NodeExecutionStatus.CRASHED);
                    execution.setErrorCode("RUNTIME_CRASHED");
                    execution.setErrorMessage("Execution crashed after backend restart reconciliation");
                    execution.setFinishedAt(now);
                    return nodeExecutionRepository.save(execution);
                })
                .orElse(null);

        appendAuditInternal(
                runId,
                crashedExecution == null ? null : crashedExecution.getId(),
                null,
                AuditEvent.RUN_CRASHED,
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "previous_run_status", RunStatus.RUNNING.name().toLowerCase(Locale.ROOT),
                        "current_node_id", run.getCurrentNodeId(),
                        "crashed_node_execution_id", crashedExecution == null ? null : crashedExecution.getId(),
                        "reason", TextUtil.trimToNull(reason) == null ? "backend_restart_reconciliation" : TextUtil.trimToNull(reason)
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetCrashedRunForRecovery(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.CRASHED) {
            throw new ConflictException("Crash recovery is allowed only for crashed runs");
        }
        run.setStatus(RunStatus.RUNNING);
        run.setFinishedAt(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                null,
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
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED) {
            return run;
        }
        run.setStatus(RunStatus.FAILED);
        run.setPublishStatus(RunPublishStatus.SKIPPED);
        run.setErrorCode(errorCode);
        run.setErrorMessage(message);
        run.setFinishedAt(clockPort.now());
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                null,
                null,
                AuditEvent.RUN_FAILED,
                ActorType.SYSTEM,
                "runtime",
                Map.of(
                        "error_code", errorCode,
                        "error_message", message
                )
        );
        return run;
    }

    private AuditEventEntity appendAuditInternal(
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
        UUID scheduleId = run.getScheduleId();
        if (scheduleId == null || run.getId() == null || run.getStatus() == null) {
            return;
        }
        RunScheduleEntity schedule = runScheduleRepository.findById(scheduleId).orElse(null);
        if (schedule == null || !Objects.equals(schedule.getLastRunId(), run.getId())) {
            return;
        }
        schedule.setLastRunStatus(run.getStatus().name().toLowerCase(Locale.ROOT));
        schedule.setUpdatedAt(clockPort.now());
        runScheduleRepository.save(schedule);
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

    private String asString(Object value) {
        if (value == null) {
            return null;
        }
        return String.valueOf(value);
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
