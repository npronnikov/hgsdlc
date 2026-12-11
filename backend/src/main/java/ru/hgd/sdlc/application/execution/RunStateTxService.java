package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.domain.execution.RunStartFailure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import lombok.RequiredArgsConstructor;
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
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunStopReason;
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
import java.util.function.Consumer;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;

@Service
@RequiredArgsConstructor
public class RunStateTxService {
    private static final Logger log = LoggerFactory.getLogger(RunStateTxService.class);
    private static final List<GateStatus> OPEN_GATE_STATUSES = List.of(
            GateStatus.AWAITING_INPUT,
            GateStatus.AWAITING_ASSIGNEE_DECISION,
            GateStatus.REVIEW_IN_PROGRESS,
            GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION,
            GateStatus.TAKEOVER_IN_PROGRESS,
            GateStatus.FAILED_VALIDATION
    );

    private final ru.hgd.sdlc.application.execution.service.RunCreationGuard creationGuard;
    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final JsonPayloads jsonPayloads;
    private final ClockPort clockPort;
    private final AfterCommitHookDispatcher hookDispatcher;
    private final GateReviewOutcomeTxService reviewOutcomeTxService;
    private final ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService finalizationReceipts;
    private final HumanApprovalContract approvalContract;
    private final ExternalGateBindingService externalGateBindingService;
    private final RunExternalGateBindingRepository externalGateBindingRepository;
    private final RunWorkerQueueRepository workerQueue;
    private ExternalGateTxService externalGateTransactions;

    @Autowired(required = false)
    void configureExternalGateTransactions(ExternalGateTxService transactions) {
        this.externalGateTransactions = transactions;
    }

    @Transactional(propagation = Propagation.REQUIRED,
            noRollbackFor = ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException.class)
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
            boolean debugMode,
            UUID scheduleId,
            Instant scheduledFor,
            List<RunRepositoryEntity> repositories,
            String mcpSnapshotJson,
            FlowModel flowModel,
            Map<String, String> externalGateChoices,
            String debugFlowBaselineJson,
            Consumer<RunEntity> insertOwnedRun
    ) {
        creationGuard.check(projectId, targetBranch, debugMode, launchSource);
        RunEntity entity = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch(targetBranch)
                .flowCanonicalName(flowCanonicalName)
                .flowSnapshotJson(flowSnapshotJson)
                .debugFlowBaselineJson(debugFlowBaselineJson)
                .modelResolutionJson(modelResolutionJson)
                .checkpointMode("PER_ATTEMPT")
                .launchSource(launchSource)
                .benchmarkProtected(launchSource == RunLaunchSource.BENCHMARK)
                .aiSessionMode(aiSessionMode)
                .runSessionId(runSessionId)
                .publishMode(publishMode)
                .workBranch(workBranch)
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
                .mcpSnapshotJson(mcpSnapshotJson)
                .createdBy(createdBy)
                .createdAt(createdAt)
                .gateMode(gateMode)
                .debugMode(debugMode)
                .build();
        if (insertOwnedRun == null) {
            runRepository.save(entity);
        } else {
            insertOwnedRun.accept(entity);
        }
        if (repositories != null && !repositories.isEmpty()) {
            runRepositoryRepository.saveAll(repositories);
        }
        externalGateBindingService.bindForRun(runId, flowModel, externalGateChoices);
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
                        "work_branch", workBranch
                )
        );
        return entity;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean publishWorkspaceReady(RunWork work, RunWorkspaceManifest manifest) {
        return publishWorkspaceReadyInTransaction(work, manifest);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean publishBenchmarkWorkspaceReady(RunWork work, RunWorkspaceManifest manifest) {
        return publishWorkspaceReadyInTransaction(work, manifest);
    }

    @Transactional
    public boolean failOwnedWorkspacePreparation(RunWork work, String errorCode, String message) {
        if (!workerQueue.lockForTransition(work, RunStatus.CREATED)) {
            return false;
        }
        recordRunFailure(getRun(work.runId()), null, null, errorCode, message, Map.of());
        return true;
    }

    private boolean publishWorkspaceReadyInTransaction(RunWork work, RunWorkspaceManifest manifest) {
        var checkout = manifest.checkout();
        if (manifest.schemaVersion() != 1 || checkout.schemaVersion() != 1
                || !work.runId().equals(checkout.runId()) || !work.workerId().equals(checkout.workerId())) {
            throw new ConflictException("Workspace manifest does not describe the assigned Run");
        }
        if (!workerQueue.lockForTransition(work, RunStatus.CREATED)) {
            return false;
        }
        RunEntity run = getRun(work.runId());
        var repositories = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
        var aliases = repositories.stream().map(RunRepositoryEntity::getAlias)
                .collect(java.util.stream.Collectors.toSet());
        if (aliases.isEmpty() || !aliases.equals(checkout.baseShas().keySet())) {
            throw new ConflictException("Workspace manifest does not describe all selected repositories");
        }
        for (var repository : repositories) {
            String sha = checkout.baseShas().get(repository.getAlias());
            if (repository.getBaseHeadSha() == null) {
                runRepositoryRepository.recordBaseHeadSha(run.getId(), repository.getAlias(), sha);
            } else if (!repository.getBaseHeadSha().equals(sha)) {
                throw new ConflictException("Workspace checkout conflicts with the recorded base SHA");
            }
        }
        run.setContextFileManifestJson(jsonPayloads.toJson(manifest.contextPaths()));
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedAt(clockPort.now());
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(run.getId(), null, null, "workspace_prepared", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("workspace_root", run.getWorkspaceRoot(), "worker_id", work.workerId()));
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunStarted(UUID runId, Instant startedAt) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus() == RunStatus.CREATED) {
            externalGateBindingRepository.assertRunAdaptersAvailable(runId);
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

    private void queueForExecutor(RunEntity run, Instant now) {
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedReason("executor_capacity");
        run.setQueuedAt(now);
        appendAuditInternal(run.getId(), null, null, AuditEvent.RUN_QUEUED,
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf("reason", run.getQueuedReason()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordStopRequested(RunEntity run, ActorType actorType, String actorId) {
        recordStopRequested(run, actorType, actorId, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordStopRequested(RunEntity run, ActorType actorType, String actorId, RunStopReason reason) {
        RunStatus previous = run.getStatus();
        run.setStatus(RunStatus.STOPPING);
        if (reason != null) {
            run.setErrorCode(reason.name());
            run.setErrorMessage(reason.message());
        }
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        var details = jsonPayloads.mapOf("from_status", previous.name().toLowerCase(Locale.ROOT));
        if (reason != null) {
            details.put("reason", reason.name());
        }
        appendAuditInternal(run.getId(), null, null, AuditEvent.RUN_STOP_REQUESTED, actorType, actorId, details);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity cancelRun(UUID runId, String actorId) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus().isStoppingOrCancelled()
                || run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.FAILED) {
            return run;
        }
        return completeCancellation(run, lockOpenGate(runId), ActorType.HUMAN, actorId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOwnedStop(RunEntity run, String workerId) {
        if (run.getStatus() != RunStatus.STOPPING) {
            throw new ConflictException("Run is no longer stopping");
        }
        if (run.getAcpProcessPid() != null || run.getAcpProcessStatus() != null) {
            run.setAcpProcessPid(null);
            run.setAcpProcessStatus(AcpProcessStatus.STOPPED);
            run.setAcpProcessLastSeenAt(clockPort.now());
        }
        if (externalGateTransactions != null) externalGateTransactions.cancelOwnedExternalGate(run);
        completeCancellation(run, lockOpenGate(run.getId()), ActorType.SYSTEM, workerId);
    }

    private Optional<GateInstanceEntity> lockOpenGate(UUID runId) {
        return gateInstanceRepository.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, OPEN_GATE_STATUSES)
                .flatMap(candidate -> gateInstanceRepository.findByIdForUpdate(candidate.getId()))
                .filter(candidate -> OPEN_GATE_STATUSES.contains(candidate.getStatus()));
    }

    private RunEntity completeCancellation(RunEntity run, Optional<GateInstanceEntity> gateToClose,
            ActorType actorType, String actorId) {
        UUID runId = run.getId();
        RunStatus fromStatus = run.getStatus();
        run.setStatus(RunStatus.CANCELLED);
        run.setQueuedGateId(null);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        Instant now = clockPort.now();
        run.setFinishedAt(now);
        boolean operatorStop = fromStatus == RunStatus.STOPPING
                && RunStopReason.WORKER_OPERATOR_SHUTDOWN.name().equals(run.getErrorCode());
        if (operatorStop && run.getPublishStatus() == RunPublishStatus.RUNNING) {
            run.setPublishStatus(RunPublishStatus.UNKNOWN);
            markUnconfirmedPublicationOutcomes(run);
        } else if (!operatorStop || run.getPublishStatus() == RunPublishStatus.PENDING) {
            run.setPublishStatus(RunPublishStatus.SKIPPED);
        }
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        gateToClose.ifPresent(gate -> {
            gate.setStatus(GateStatus.CANCELLED);
            gate.setClosedAt(now);
            gateInstanceRepository.save(gate);
        });

        List<NodeExecutionEntity> cancellableExecutions = nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                runId,
                List.of(NodeExecutionStatus.CREATED, NodeExecutionStatus.RUNNING, NodeExecutionStatus.WAITING_GATE,
                        NodeExecutionStatus.WAITING_EXTERNAL_GATE)
        );
        for (NodeExecutionEntity execution : cancellableExecutions) {
            execution.setStatus(NodeExecutionStatus.CANCELLED);
            execution.setFinishedAt(now);
            nodeExecutionRepository.save(execution);
        }

        var details = jsonPayloads.mapOf("from_status", fromStatus.name().toLowerCase(Locale.ROOT));
        if (operatorStop) {
            details.put("reason", RunStopReason.WORKER_OPERATOR_SHUTDOWN.name());
        }
        appendAuditInternal(runId, null, null, AuditEvent.RUN_CANCELLED, actorType, actorId, details);
        return run;
    }

    private void markUnconfirmedPublicationOutcomes(RunEntity run) {
        for (var repository : runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())) {
            var push = repository.getPushStatus();
            var pr = repository.getPrStatus();
            boolean pushUnconfirmed = push == RunPublishStatus.RUNNING;
            boolean prUnconfirmed = pr == RunPublishStatus.RUNNING
                    || (run.getPublishMode() == RunPublishMode.PR && push == RunPublishStatus.SUCCEEDED
                        && pr == RunPublishStatus.PENDING);
            if (pushUnconfirmed || prUnconfirmed) {
                runRepositoryRepository.updatePublishState(run.getId(), repository.getAlias(), RunPublishStatus.UNKNOWN,
                        pushUnconfirmed ? RunPublishStatus.UNKNOWN : push,
                        prUnconfirmed ? RunPublishStatus.UNKNOWN : pr,
                        repository.getPublishCommitSha(), repository.getPrUrl(), repository.getPrNumber());
            }
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void saveGateRunState(RunEntity run, GateInstanceEntity gate, String event,
                                          ActorType actorType, String actor, Map<String, Object> details) {
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(run.getId(), gate.getNodeExecutionId(), gate.getId(), event, actorType, actor, details);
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

            appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    "gate_approve_commit_created", ActorType.SYSTEM, "runtime", command.approveCommitAuditPayload());
            appendAuditInternal(command.runId(), command.nodeExecutionId(), command.gateId(),
                    AuditEvent.GATE_APPROVED, actor.actorType(), actor.actorId(),
                    decisionAudit(actor, jsonPayloads.mapOf(
                            "comment", command.comment(),
                            "reviewed_artifact_version_ids",
                            command.reviewedArtifactVersionIds() == null ? List.of() : command.reviewedArtifactVersionIds()
                    )));
            appendAuditInternal(command.runId(), command.nodeExecutionId(), null,
                    "node_execution_succeeded", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));

            queueForExecutor(run, now);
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
        appendAuditInternal(run.getId(), execution.getId(), gate.getId(), AuditEvent.GATE_INPUT_SUBMITTED,
                ActorType.HUMAN, actorId, jsonPayloads.mapOf("comment", comment));
        appendAuditInternal(run.getId(), execution.getId(), null, "node_execution_succeeded", ActorType.SYSTEM,
                "runtime", Map.of("node_id", execution.getNodeId(), "node_kind", execution.getNodeKind()));
        appendAuditInternal(run.getId(), null, gate.getId(), "transition_applied", ActorType.SYSTEM, "runtime",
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
        return moveToNode(run, nodeExecutionId, gateId, targetNodeId, transitionLabel, payloadDetails, RunStatus.RUNNING);
    }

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
    public boolean queueOwnedRetry(RunWork work, RevisitWorkspaceService.RevisitCheckpoint checkpoint,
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

    private RunEntity moveToNode(RunEntity run, UUID nodeExecutionId, UUID gateId, String targetNodeId,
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
        validateAndExcludeReworkSelection(runId, targetNodeId, sourceExecutionId, selection,
                preAttemptSha, checkpointRef);
        return applyPreparedRevisit(run, sourceExecutionId, gateId, targetNodeId, sourceRoute, keepChanges,
                preAttemptSha, checkpointRef, selection, details, RunStatus.RUNNING);
    }

    private RunEntity applyPreparedRevisit(RunEntity run, UUID sourceExecutionId, UUID gateId,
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
        appendAuditInternal(runId, failedExecutionId, null, "transition_applied",
                ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                        "transition", "retry", "source_route", "retry",
                        "target_node_id", failed.getNodeId(),
                        "failed_execution_id", failedExecutionId,
                        "pre_attempt_sha", preAttemptSha, "checkpoint_ref", checkpointRef));
        return run;
    }

    private void validateAndExcludeReworkSelection(UUID runId, String targetNodeId, UUID sourceExecutionId,
            RevisitWorkspaceService.RevisitSelection selection, String preAttemptSha, String checkpointRef) {
        validateAndExcludeReworkSelection(runId, targetNodeId, sourceExecutionId, selection, preAttemptSha,
                checkpointRef, NodeExecutionStatus.SUCCEEDED);
    }

    private void validateAndExcludeReworkSelection(UUID runId, String targetNodeId, UUID sourceExecutionId,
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
        List<AuditEventEntity> events = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId);
        long sourceStartSequence = events.stream()
                .filter(event -> "node_execution_started".equals(event.getEventType())
                        && sourceExecutionId.equals(event.getNodeExecutionId()))
                .mapToLong(AuditEventEntity::getSequenceNo).findFirst()
                .orElseThrow(() -> new ConflictException("Revisit source start event is missing"));
        for (AuditEventEntity event : events) {
            if (event.getSequenceNo() <= sourceStartSequence
                    || !"node_execution_started".equals(event.getEventType())) continue;
            NodeExecutionEntity later = getNodeExecution(runId, event.getNodeExecutionId());
            if (Boolean.TRUE.equals(later.getCurrentLine())) {
                throw new ConflictException("Current line advanced after revisit preparation");
            }
        }
        for (NodeExecutionEntity execution : excluded) execution.setCurrentLine(false);
        nodeExecutionRepository.saveAll(excluded);
    }

    private void appendPerAttemptRestoreAudit(UUID runId, UUID gateId,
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
            appendAuditInternal(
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
            appendAuditInternal(
                    command.runId(),
                    command.gateNodeExecutionId(),
                    null,
                    "node_execution_succeeded",
                    ActorType.SYSTEM,
                    "runtime",
                    Map.of("node_id", command.sourceNodeId(), "node_kind", gateExecution.getNodeKind())
            );

            if (run.usesPerAttemptCheckpoints()) {
                validateAndExcludeReworkSelection(command.runId(), command.targetNodeId(),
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
                    appendPerAttemptRestoreAudit(command.runId(), command.gateId(),
                            command.targetNodeId(), command.selection());
                } else if (actor.receipt() != null) {
                    var raw = jsonPayloads.parseMap(gate.getPayloadJson()).get(ru.hgd.sdlc.application.execution.support.GateFinalizationIntent.PAYLOAD_KEY);
                    var intent = jsonPayloads.parse(jsonPayloads.toJson(raw), ru.hgd.sdlc.application.execution.support.GateFinalizationIntent.class);
                    appendAuditInternal(command.runId(), intent.checkpoint().executionId(), command.gateId(),
                            "revisit_workspace_restored", ActorType.SYSTEM, "runtime", jsonPayloads.mapOf(
                                    "target_node_id", command.targetNodeId(), "repositories", intent.checkpoint().repositories().stream()
                                            .map(repository -> jsonPayloads.mapOf("alias", repository.alias(), "pre_attempt_sha", repository.commitSha(),
                                                    "checkpoint_ref", repository.checkpointRef(), "project_root", repository.projectRoot())).toList()));
                }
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
            if (run.usesPerAttemptCheckpoints()) {
                payload.put("target_execution_id", command.selection().targetExecutionId());
                payload.put("excluded_execution_ids", command.selection().excludedExecutionIds());
            }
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

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseRunRetryReservation(UUID runId) {
        runRepository.findById(runId).ifPresent(this::clearFailedRunRetryReservation);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean releaseOwnedRetryReservation(RunWork work) {
        if (!workerQueue.lockForTransition(work, RunStatus.FAILED)) {
            return false;
        }
        clearFailedRunRetryReservation(getRun(work.runId()));
        return true;
    }

    private void clearFailedRunRetryReservation(RunEntity run) {
        if (run.getStatus() == RunStatus.FAILED && run.getExternalGateRetryReservedAt() != null) {
            run.setExternalGateRetryReservedAt(null);
            runRepository.save(run);
        }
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

        queueForExecutor(run, now);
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
    public boolean isRunAbsentAfterCreation(UUID projectId, UUID runId) {
        return creationGuard.isRunAbsentAfterCreation(projectId, runId);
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
        appendAuditInternal(runId, null, null, AuditEvent.RUN_CRASHED, ActorType.SYSTEM, "runtime",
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

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunCrashed(UUID runId, String reason) {
        RunEntity run = RunStatusChangeLock.lock(runRepository, runScheduleRepository, runId);
        if (run.getStatus() != RunStatus.RUNNING) {
            return run;
        }

        var attempt = nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                runId, List.of(NodeExecutionStatus.CREATED, NodeExecutionStatus.RUNNING)).stream().findFirst();
        return recordInterruptedExecution(run, attempt, reason);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reconcileInterruptedOwnedExecution(RunWork work, RunStatus interruptedStatus) {
        return reconcileInterruptedOwnedExecution(work, interruptedStatus, "worker_restart_reconciliation");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reconcileShutdownOwnedExecution(RunWork work) {
        return reconcileInterruptedOwnedExecution(work, RunStatus.RUNNING, "worker_shutdown");
    }

    private boolean reconcileInterruptedOwnedExecution(RunWork work, RunStatus interruptedStatus, String reason) {
        if (interruptedStatus != RunStatus.RUNNING && interruptedStatus != RunStatus.STOPPING) {
            throw new IllegalArgumentException("Expected a running or stopping Run");
        }
        if (!workerQueue.lockForTransition(work, interruptedStatus)) {
            return false;
        }

        var run = getRun(work.runId());
        if (interruptedStatus == RunStatus.STOPPING) {
            completeOwnedStop(run, work.workerId());
            return true;
        }

        var attempt = Optional.ofNullable(work.attemptId())
                .flatMap(id -> nodeExecutionRepository.findByIdAndRunId(id, work.runId()))
                .filter(row -> row.getStatus() == NodeExecutionStatus.RUNNING
                        || row.getStatus() == NodeExecutionStatus.CREATED);
        if (run.getAcpProcessPid() != null || run.getAcpProcessStatus() == AcpProcessStatus.ACTIVE
                || run.getAcpProcessStatus() == AcpProcessStatus.IDLE) {
            run.setAcpProcessPid(null);
            run.setAcpProcessStatus(AcpProcessStatus.SUSPENDED);
            run.setAcpProcessLastSeenAt(clockPort.now());
        }
        recordInterruptedExecution(run, attempt, reason);
        return true;
    }

    private RunEntity recordInterruptedExecution(RunEntity run, Optional<NodeExecutionEntity> attempt, String reason) {
        UUID runId = run.getId();
        Instant now = clockPort.now();
        run.setStatus(RunStatus.CRASHED);
        run.setErrorCode("RUNTIME_CRASHED");
        boolean workerShutdown = "worker_shutdown".equals(reason);
        run.setErrorMessage(workerShutdown
                ? "Run was interrupted by worker shutdown and requires manual recovery"
                : "Run crashed after backend restart reconciliation; manual recovery is required");
        run.setFinishedAt(now);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);

        NodeExecutionEntity crashedExecution = attempt.map(execution -> {
            execution.setStatus(NodeExecutionStatus.CRASHED);
            execution.setErrorCode("RUNTIME_CRASHED");
            execution.setErrorMessage(workerShutdown ? "Execution was interrupted by worker shutdown"
                    : "Execution crashed after backend restart reconciliation");
            execution.setFinishedAt(now);
            return nodeExecutionRepository.save(execution);
        }).orElse(null);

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
                        "reason", reason));
        return run;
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
    public boolean queueRecoveredOwnedRun(RunWork work, RevisitWorkspaceService.RevisitCheckpoint checkpoint,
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
            if (!matchesCheckpoint(work, attempt, checkpoint)) {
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

    private boolean matchesCheckpoint(RunWork work, NodeExecutionEntity attempt,
            RevisitWorkspaceService.RevisitCheckpoint checkpoint) {
        return checkpoint.executionId().equals(attempt.getId()) && checkpoint.version() == attempt.getResourceVersion()
                && checkpoint.targetNodeId().equals(work.nodeId())
                && Objects.equals(checkpoint.preAttemptSha(), attempt.getPreAttemptSha())
                && Objects.equals(checkpoint.checkpointRef(), attempt.getCheckpointRef());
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
        appendAuditInternal(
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
            recordRunFailure(run, null, null, errorCode, message, Map.of());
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
            appendAuditInternal(runId, executionId, gateId, AuditEvent.NODE_EXECUTION_FAILED,
                    ActorType.SYSTEM, "runtime", Map.of("error_code", errorCode, "error_message", message));
        }
        recordRunFailure(run, executionId, gateId, errorCode, message, Map.of());
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failNodeStart(UUID runId, String nodeId, long epoch) {
        RunEntity run = runRepository.findByIdForUpdate(runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.RUNNING || run.getDebugContinuationEpoch() != epoch
                || !Objects.equals(run.getCurrentNodeId(), nodeId)) {
            return false;
        }
        recordRunFailure(run, null, null, "NODE_EXECUTION_START_FAILED", "Could not create a node execution",
                Map.of("node_id", nodeId));
        return true;
    }

    private void recordRunFailure(RunEntity run, UUID executionId, UUID gateId, String errorCode, String message,
                                  Map<String, Object> details) {
        run.setStatus(RunStatus.FAILED);
        run.setPublishStatus(RunPublishStatus.SKIPPED);
        run.setErrorCode(errorCode);
        run.setErrorMessage(message);
        run.setFinishedAt(clockPort.now());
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
        try {
            runScheduleRepository.updateLastRunStatusIfLastRunMatches(scheduleId, run.getId(),
                    run.getStatus().name().toLowerCase(Locale.ROOT), clockPort.now());
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            // Bulk updates flush pending Run/gate changes; preserve their conflict contract.
            throw new ConflictException("Run state changed concurrently");
        }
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
