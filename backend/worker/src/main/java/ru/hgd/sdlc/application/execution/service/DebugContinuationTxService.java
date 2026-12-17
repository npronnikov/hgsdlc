package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Objects;

@Service
public class DebugContinuationTxService {
    private final ExecutionRunRepository runs;
    private final ExecutionNodeExecutionRepository executions;
    private final ExecutionAuditEventRepository audits;
    private final DebugContinuationRepository continuations;
    private final DebugContinuationGuard continuationGuard;
    private final CurrentRunLineService currentLine;
    private final JsonPayloads json;
    private RunWorkerQueueRepository queue;

    @Autowired
    private CatalogExecutionSnapshots catalogSnapshots;

    @Autowired
    void configureQueue(RunWorkerQueueRepository queue) {
        this.queue = queue;
    }

    public DebugContinuationTxService(ExecutionRunRepository runs,
            ExecutionNodeExecutionRepository executions, ExecutionAuditEventRepository audits,
            DebugContinuationRepository continuations, CurrentRunLineService currentLine, JsonPayloads json,
            DebugContinuationGuard continuationGuard) {
        this.runs = runs;
        this.executions = executions;
        this.audits = audits;
        this.continuations = continuations;
        this.continuationGuard = continuationGuard;
        this.currentLine = currentLine;
        this.json = json;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity prepare(UUID runId, String requestKey, UUID checkpointExecutionId,
            long draftVersion, long expectedRunVersion, String frozenPayloadJson) {
        return prepare(null, null, runId, requestKey, checkpointExecutionId, draftVersion, expectedRunVersion, frozenPayloadJson);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity prepare(RunWork work, RunStatus status, UUID runId, String requestKey,
            UUID checkpointExecutionId, long draftVersion, long expectedRunVersion, String frozenPayloadJson) {
        requireWork(work, status, runId);
        RunEntity run = lockedRun(runId);
        var existing = continuations.findByRunIdAndRequestKey(runId, requestKey);
        if (existing.isPresent()) {
            DebugContinuationEntity operation = existing.get();
            var existingPayload = json.parse(operation.getFrozenPayloadJson(),
                    FrozenDebugContinuation.class);
            var requestedPayload = json.parse(frozenPayloadJson,
                    FrozenDebugContinuation.class);
            if (!operation.getCheckpointNodeExecutionId().equals(checkpointExecutionId)
                    || operation.getDraftResourceVersion() != draftVersion
                    || !json.parseMap(existingPayload.requestBodyJson())
                            .equals(json.parseMap(requestedPayload.requestBodyJson()))) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED");
            }
            return operation;
        }
        requireNoPendingIntent(runId);
        if (run.getResourceVersion() != expectedRunVersion) {
            throw new ConflictException("RUN_VERSION_CHANGED");
        }
        if (!eligible(run)) {
            throw new ConflictException("RUN_NOT_ELIGIBLE");
        }
        NodeExecutionEntity anchor = executions.findByIdAndRunId(checkpointExecutionId, runId)
                .orElseThrow(() -> new ConflictException("CHECKPOINT_MISSING"));
        if (!Boolean.TRUE.equals(anchor.getCurrentLine())) {
            throw new ConflictException("CHECKPOINT_NOT_CURRENT_LINE");
        }
        Instant now = Instant.now();
        return continuations.save(DebugContinuationEntity.builder().id(UUID.randomUUID()).runId(runId)
                .requestKey(requestKey).checkpointNodeExecutionId(checkpointExecutionId)
                .draftResourceVersion(draftVersion).frozenPayloadJson(frozenPayloadJson)
                .status(DebugContinuationStatus.PREPARED).createdAt(now).updatedAt(now).build());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markRestoring(UUID runId, UUID operationId) {
        return markRestoring(null, null, runId, operationId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markRestoring(RunWork work, RunStatus status, UUID runId, UUID operationId) {
        requireWork(work, status, runId);
        lockedRun(runId);
        DebugContinuationEntity operation = requireOperation(runId, operationId);
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED
                || operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return operation;
        operation.setStatus(DebugContinuationStatus.RESTORING);
        operation.setFailureCode(null);
        operation.setUpdatedAt(Instant.now());
        return continuations.save(operation);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markNeedsRestore(UUID runId, UUID operationId) {
        return markNeedsRestore(runId, operationId, "RESTORE_FAILED");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markNeedsRestore(UUID runId, UUID operationId, String failureCode) {
        return markNeedsRestore(null, null, runId, operationId, failureCode);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markNeedsRestore(RunWork work, RunStatus status, UUID runId, UUID operationId, String failureCode) {
        requireWork(work, status, runId);
        lockedRun(runId);
        DebugContinuationEntity operation = requireOperation(runId, operationId);
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED
                || operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return operation;
        return recordNeedsRestore(operation, failureCode);
    }

    /** Verified startup can report an interrupted restore without changing the Run or touching Git. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reconcileInterruptedRestore(RunWork work, RunStatus status) {
        if (!queue.lockForStartupTransition(work, status)) {
            return false;
        }
        if (eligible(lockedRun(work.runId()))) {
            for (var operation : continuations.findByRunIdAndStatusNot(work.runId(), DebugContinuationStatus.COMMITTED)) {
                if (operation.getStatus() == DebugContinuationStatus.RESTORING) {
                    recordNeedsRestore(operation, "RESTORE_INTERRUPTED");
                }
            }
        }
        return true;
    }

    private DebugContinuationEntity recordNeedsRestore(DebugContinuationEntity operation, String failureCode) {
        operation.setStatus(DebugContinuationStatus.NEEDS_RESTORE);
        operation.setFailureCode(failureCode);
        operation.setUpdatedAt(Instant.now());
        return continuations.save(operation);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity commit(UUID runId, UUID operationId, UUID checkpointExecutionId, String actorId) {
        return commit(null, null, runId, operationId, checkpointExecutionId, actorId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity commit(RunWork work, RunStatus status, UUID runId, UUID operationId, UUID checkpointExecutionId, String actorId) {
        requireWork(work, status, runId);
        RunEntity run = lockedRun(runId);
        DebugContinuationEntity operation = requireOperation(runId, operationId);
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED
                || operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return run;
        if (!operation.getCheckpointNodeExecutionId().equals(checkpointExecutionId) || !eligible(run)) {
            throw new ConflictException("CONTINUATION_STATE_CHANGED");
        }
        NodeExecutionEntity anchor = executions.findByIdAndRunId(checkpointExecutionId, runId)
                .orElseThrow(() -> new ConflictException("CHECKPOINT_MISSING"));
        List<UUID> suffix = currentLine.activeSuffixFromAnchor(runId, checkpointExecutionId);
        FrozenDebugContinuation payload = json.parse(operation.getFrozenPayloadJson(),
                FrozenDebugContinuation.class);
        RevisitCheckpoint checkpoint = payload.checkpoint();
        if (checkpoint == null || !checkpoint.executionId().equals(checkpointExecutionId)
                || !checkpoint.targetNodeId().equals(anchor.getNodeId())
                || checkpoint.version() != anchor.getResourceVersion()
                || !Objects.equals(checkpoint.preAttemptSha(), anchor.getPreAttemptSha())
                || !Objects.equals(checkpoint.checkpointRef(), anchor.getCheckpointRef())) {
            throw new ConflictException("CONTINUATION_STATE_CHANGED");
        }
        Object expected = json.parseMap(payload.requestBodyJson()).get("expected_run_resource_version");
        if (!(expected instanceof Number version) || version.longValue() != run.getResourceVersion()) {
            throw new ConflictException("CONTINUATION_STATE_CHANGED");
        }
        String snapshot = payload.snapshotJson();
        if (snapshot == null) throw new ConflictException("Frozen continuation snapshot is missing");
        var excluded = executions.findByRunIdAndIdIn(runId, suffix);
        for (NodeExecutionEntity execution : excluded) execution.setCurrentLine(false);
        executions.saveAll(excluded);
        RunStatus oldStatus = run.getStatus();
        run.setFlowSnapshotJson(snapshot);
        if (payload.catalogSnapshotJson() != null) {
            catalogSnapshots.saveRunSnapshot(runId, payload.catalogSnapshotJson());
            run.setCatalogSnapshotJson(payload.catalogSnapshotJson());
        }
        run.setCurrentNodeId(anchor.getNodeId());
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        run.setStatus(work == null ? RunStatus.RUNNING : RunStatus.QUEUED);
        run.setQueuedReason(work == null ? null : "executor_capacity");
        run.setQueuedAt(work == null ? null : Instant.now());
        run.setRunSessionId(null);
        run.setDebugNewSessionPending(true);
        run.setDebugContinuationEpoch(run.getDebugContinuationEpoch() + 1);
        if (oldStatus == RunStatus.CANCELLED) run.setPublishStatus(RunPublishStatus.PENDING);
        runs.save(run);
        operation.setStatus(DebugContinuationStatus.NEEDS_DISPATCH);
        operation.setDispatchEpoch(run.getDebugContinuationEpoch());
        operation.setFailureCode(null);
        operation.setUpdatedAt(Instant.now());
        continuations.save(operation);
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeExecutionId(checkpointExecutionId).eventType("debug_continuation_committed")
                .eventTime(Instant.now()).actorType(ActorType.HUMAN).actorId(actorId)
                .payloadJson(json.toJson(Map.of("operation_id", operationId.toString(),
                        "checkpoint_node_execution_id", checkpointExecutionId.toString(),
                        "excluded_execution_ids", suffix.stream().map(UUID::toString).toList(),
                        "new_epoch", run.getDebugContinuationEpoch())))
                .build());
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public DebugContinuationEntity readOperation(UUID runId, UUID operationId) {
        return requireOperation(runId, operationId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markDispatched(UUID runId, UUID operationId) {
        RunEntity run = lockedRun(runId);
        DebugContinuationEntity operation = requireOperation(runId, operationId);
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED) return operation;
        requireDispatchEpoch(run, operation);
        operation.setStatus(DebugContinuationStatus.COMMITTED);
        operation.setFailureCode(null);
        operation.setUpdatedAt(Instant.now());
        return continuations.save(operation);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DebugContinuationEntity markDispatchRejected(UUID runId, UUID operationId) {
        RunEntity run = lockedRun(runId);
        DebugContinuationEntity operation = requireOperation(runId, operationId);
        requireDispatchEpoch(run, operation);
        operation.setFailureCode("DISPATCH_REJECTED");
        operation.setUpdatedAt(Instant.now());
        return continuations.save(operation);
    }

    @Transactional(readOnly = true)
    public boolean hasWorkerProgress(UUID runId, UUID operationId) {
        boolean afterCommit = false;
        for (AuditEventEntity event : audits.findByRunIdAndEventTypeInOrderBySequenceNoAsc(runId,
                List.of("debug_continuation_committed", "node_execution_started", "transition_applied",
                        "publish_started", AuditEvent.RUN_COMPLETED, AuditEvent.RUN_FAILED))) {
            if ("debug_continuation_committed".equals(event.getEventType())
                    && operationId.toString().equals(json.parseMap(event.getPayloadJson()).get("operation_id"))) {
                afterCommit = true;
                continue;
            }
            if (afterCommit && event.getActorType() == ActorType.SYSTEM
                    && "runtime".equals(event.getActorId())
                    && ("node_execution_started".equals(event.getEventType())
                    || "transition_applied".equals(event.getEventType())
                    || "publish_started".equals(event.getEventType())
                    || AuditEvent.RUN_COMPLETED.equals(event.getEventType())
                    || AuditEvent.RUN_FAILED.equals(event.getEventType()))) return true;
        }
        return false;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reopenUnstartedDispatch(UUID runId) {
        RunEntity run = lockedRun(runId);
        if (run.getStatus() != RunStatus.RUNNING) return false;
        DebugContinuationEntity operation = continuations.findLatestByRunId(runId).orElse(null);
        if (operation == null
                || (operation.getStatus() != DebugContinuationStatus.NEEDS_DISPATCH
                    && operation.getStatus() != DebugContinuationStatus.COMMITTED)
                || operation.getDispatchEpoch() == null
                || operation.getDispatchEpoch() != run.getDebugContinuationEpoch()
                || hasWorkerProgress(runId, operation.getId())) return false;
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED) {
            operation.setStatus(DebugContinuationStatus.NEEDS_DISPATCH);
            operation.setFailureCode("DISPATCH_RETRY_REQUIRED");
            operation.setUpdatedAt(Instant.now());
            continuations.save(operation);
        }
        return true;
    }

    /** The owned attempt start already holds the Run and worker locks. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void acknowledgeOwnedDispatch(RunEntity run) {
        if (run.getDebugContinuationEpoch() == 0) {
            return;
        }
        continuations.findLatestByRunId(run.getId())
                .filter(operation -> operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH)
                .filter(operation -> Objects.equals(operation.getDispatchEpoch(), run.getDebugContinuationEpoch()))
                .ifPresent(operation -> {
                    operation.setStatus(DebugContinuationStatus.COMMITTED);
                    operation.setFailureCode(null);
                    operation.setUpdatedAt(Instant.now());
                    continuations.save(operation);
                });
    }

    private void requireWork(RunWork work, RunStatus status, UUID runId) {
        if (work != null && (!work.runId().equals(runId) || !queue.lockForTransition(work, status))) {
            throw new ConflictException("RUN_VERSION_CHANGED");
        }
    }

    private void requireDispatchEpoch(RunEntity run, DebugContinuationEntity operation) {
        if (operation.getStatus() != DebugContinuationStatus.NEEDS_DISPATCH
                || operation.getDispatchEpoch() == null
                || operation.getDispatchEpoch() != run.getDebugContinuationEpoch()) {
            throw new ConflictException("CONTINUATION_NOT_RETRYABLE");
        }
    }

    public void requireNoPendingIntent(UUID runId) {
        if (!continuations.findByRunIdAndStatusNot(runId, DebugContinuationStatus.COMMITTED).isEmpty()) {
            throw new ConflictException("DEBUG_CONTINUATION_PENDING");
        }
    }

    public void requireNoPendingGitRestore(UUID runId) {
        continuationGuard.requireNoPendingGitRestore(runId);
    }

    private boolean eligible(RunEntity run) {
        return !RunStartFailure.isNonRecoverable(run.getErrorCode())
                && run.isDebugMode() && run.getLaunchSource() == RunLaunchSource.FLOW_DEBUGGER
                && run.usesPerAttemptCheckpoints() && run.getDebugFlowBaselineJson() != null
                && run.getClearedAt() == null
                && (run.getStatus() == RunStatus.FAILED || run.getStatus() == RunStatus.CRASHED
                        || run.getStatus() == RunStatus.CANCELLED);
    }

    private RunEntity lockedRun(UUID runId) {
        return runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private DebugContinuationEntity requireOperation(UUID runId, UUID operationId) {
        return continuations.findByIdAndRunId(operationId, runId)
                .orElseThrow(() -> new NotFoundException("Debug continuation not found: " + operationId));
    }
}
