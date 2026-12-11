package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Commits one repository-state transition and its audit event as one short DB transaction. */
@Service
@RequiredArgsConstructor
public class FailureSnapshotTxService {
    private static final String CAPTURED_EVENT = "failure_snapshot_captured";
    private static final String PUSH_RESULT_EVENT = "failure_snapshot_push_result";

    private final FailureSnapshotRepository operations;
    private final ExecutionAuditEventRepository audits;
    private final JsonPayloads json;
    private RunWorkerQueueRepository workers;

    @Autowired
    void setWorkerQueue(RunWorkerQueueRepository workers) {
        this.workers = workers;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void verifyOwnedRun(OwnedRun owner) {
        requireCurrentOwner(owner);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FailureSnapshotOperationEntity reserve(OwnedRun owner, FailureSnapshotOperationEntity operation) {
        requireCurrentOwner(owner);
        return operations.createForLockedRun(operation);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FailureSnapshotOperationEntity update(OwnedRun owner, FailureSnapshotOperationEntity previous,
                                                  String statesJson, FailureSnapshotStatus status, boolean unresolved) {
        requireCurrentOwner(owner);
        return operations.updateRepositoryState(previous.getId(), previous.getResourceVersion(), statesJson,
                status, unresolved);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FailureSnapshotOperationEntity captured(OwnedRun owner, FailureSnapshotOperationEntity previous, String statesJson,
                                                    FailureSnapshotStatus status, boolean unresolved, String alias,
                                                    String actorId, String sourceHeadSha, String snapshotSha) {
        FailureSnapshotOperationEntity saved = update(owner, previous, statesJson, status, unresolved);
        append(saved, CAPTURED_EVENT, actorId, alias, snapshotSha, null, null, null,
                Map.of("source_head_sha", sourceHeadSha == null ? "" : sourceHeadSha));
        return saved;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FailureSnapshotOperationEntity pushResult(OwnedRun owner, FailureSnapshotOperationEntity previous, String statesJson,
                                                      FailureSnapshotStatus status, boolean unresolved, String alias,
                                                      String actorId, String snapshotSha, String remoteSha,
                                                      String outcome, String errorCode) {
        FailureSnapshotOperationEntity saved = update(owner, previous, statesJson, status, unresolved);
        append(saved, PUSH_RESULT_EVENT, actorId, alias, snapshotSha, remoteSha, outcome, errorCode, Map.of());
        return saved;
    }

    /** Marks lost local pins and records every SHA in the same transaction as the state change. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FailureSnapshotOperationEntity discardLocal(FailureSnapshotOperationEntity previous, String statesJson,
                                                       FailureSnapshotStatus status, WorkspaceCleanupReason reason,
                                                       List<DiscardedPin> pins) {
        FailureSnapshotOperationEntity saved = update(null, previous, statesJson, status, false);
        for (DiscardedPin pin : pins) {
            audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(saved.getRunId())
                    .eventType("failure_snapshot_local_discarded").eventTime(Instant.now())
                    .actorType(ActorType.SYSTEM).actorId("workspace-cleanup")
                    .payloadJson(json.toJson(Map.of(
                            "operation_id", saved.getId().toString(),
                            "alias", pin.alias(),
                            "snapshot_sha", pin.sha(),
                            "cleanup_reason", reason.name()
                    ))).build());
        }
        return saved;
    }

    private void requireCurrentOwner(OwnedRun owner) {
        if (owner == null) {
            return;
        }
        if (owner.status() == RunStatus.STOPPING || Thread.currentThread().isInterrupted()) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
        var fence = owner.fence();
        if (workers.lockForTransition(fence, owner.status())) {
            return;
        }
        var identity = new Identity(fence.workerId(), fence.incarnationId());
        if (workers.findOwnedRun(identity, fence.runId()).isEmpty()) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        throw new ConflictException("Run changed during the failure snapshot operation");
    }

    public record DiscardedPin(String alias, String sha) { }

    private void append(FailureSnapshotOperationEntity operation, String type, String actorId, String alias,
                        String snapshotSha, String remoteSha, String outcome, String errorCode,
                        Map<String, Object> additional) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("actor_id", actorId);
        payload.put("operation_id", operation.getId());
        payload.put("request_key", operation.getRequestKey());
        payload.put("branch", operation.getBranchName());
        payload.put("alias", alias);
        payload.put("snapshot_sha", snapshotSha);
        payload.put("remote_sha", remoteSha);
        payload.put("outcome", outcome);
        payload.put("error_code", errorCode);
        payload.putAll(additional);
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(operation.getRunId())
                .eventType(type).eventTime(Instant.now()).actorType(ActorType.HUMAN)
                .actorId(actorId).payloadJson(json.toJson(payload)).build());
    }
}
