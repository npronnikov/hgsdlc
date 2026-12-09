package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class DebugContinuationService implements ExecutionDebugContinuationUseCase {
    private final AuthorizationService authorization;
    private final ExecutionRunRepository runs;
    private final DebugContinuationRepository continuations;
    private final DebugContinuationTxService tx;
    private final DebugContinuationOptionsService options;
    private final DebugFlowCompatibilityService compatibility;
    private final RevisitWorkspaceService workspace;
    private final RunWorkflowLockService locks;
    private final DebugWorkerEpochService workers;
    private final RuntimeCommandService runtime;
    private final JsonPayloads json;
    private final ObjectMapper mapper;
    private RunOwnerDebugContinuation owner;

    @Autowired(required = false)
    void configureOwner(RunOwnerDebugContinuation owner) {
        this.owner = owner;
    }

    public DebugContinuationService(AuthorizationService authorization, ExecutionRunRepository runs,
            DebugContinuationRepository continuations, DebugContinuationTxService tx,
            DebugContinuationOptionsService options, DebugFlowCompatibilityService compatibility,
            RevisitWorkspaceService workspace, RunWorkflowLockService locks,
            DebugWorkerEpochService workers, RuntimeCommandService runtime, JsonPayloads json, ObjectMapper mapper) {
        this.authorization = authorization;
        this.runs = runs;
        this.continuations = continuations;
        this.tx = tx;
        this.options = options;
        this.compatibility = compatibility;
        this.workspace = workspace;
        this.locks = locks;
        this.workers = workers;
        this.runtime = runtime;
        this.json = json;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationEntity continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, User user) {
        return continueRun(null, null, runId, requestKey, checkpointExecutionId, expectedDraftVersion, expectedRunVersion, user);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOperation continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, User user, String authorization) {
        if (owner == null) {
            return DebugContinuationOperation.from(continueRun(runId, requestKey, checkpointExecutionId,
                    expectedDraftVersion, expectedRunVersion, user));
        }
        requireRights(runId, user);
        validateRequest(requestKey, checkpointExecutionId);
        String body = requestBody(checkpointExecutionId, expectedDraftVersion, expectedRunVersion);
        var saved = continuations.findByRunIdAndRequestKey(runId, requestKey).orElse(null);
        if (saved != null) {
            requireMatchingRequest(saved, body);
            if (saved.getStatus() == DebugContinuationStatus.COMMITTED) {
                return DebugContinuationOperation.from(saved);
            }
        }
        try {
            return owner.continueRun(runId, requestKey, checkpointExecutionId, expectedDraftVersion,
                    expectedRunVersion, authorization);
        } catch (RunWorkerUnavailableException unavailable) {
            var accepted = tx.readRequest(runId, requestKey).orElse(null);
            if (accepted == null || sameProgress(saved, accepted)) {
                throw unavailable;
            }
            requireMatchingRequest(accepted, body);
            return DebugContinuationOperation.from(accepted);
        }
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOperation continueOwned(RunWork work, RunStatus expectedStatus, String requestKey,
            UUID checkpointExecutionId, long expectedDraftVersion, long expectedRunVersion, User user) {
        return DebugContinuationOperation.from(continueRun(work, expectedStatus, work.runId(), requestKey,
                checkpointExecutionId, expectedDraftVersion, expectedRunVersion, user));
    }

    private DebugContinuationEntity continueRun(RunWork work, RunStatus status, UUID runId, String requestKey,
            UUID checkpointExecutionId, long expectedDraftVersion, long expectedRunVersion, User user) {
        requireRights(runId, user);
        validateRequest(requestKey, checkpointExecutionId);
        return locks.withLock(runId, () -> {
            String requestBody = requestBody(checkpointExecutionId, expectedDraftVersion, expectedRunVersion);
            var existing = continuations.findByRunIdAndRequestKey(runId, requestKey);
            if (existing.isPresent()) {
                requireMatchingRequest(existing.get(), requestBody);
                return finish(existing.get(), user, work, status);
            }
            tx.requireNoPendingIntent(runId);
            RunEntity run = requireRun(runId);
            if (run.getResourceVersion() != expectedRunVersion) throw new ConflictException("RUN_VERSION_CHANGED");
            requireEligible(run);
            var edits = compatibility.check(run, expectedDraftVersion);
            var checkpoint = workspace.verifyCheckpoint(run, checkpointExecutionId);
            String snapshot = overlayAiEdits(mapper, run.getFlowSnapshotJson(), edits.aiEdits());
            var payload = new FrozenPayload(checkpoint, snapshot, requestBody);
            String frozenPayload = json.toJson(payload);
            DebugContinuationEntity operation = work == null
                    ? tx.prepare(runId, requestKey, checkpointExecutionId, expectedDraftVersion, expectedRunVersion, frozenPayload)
                    : tx.prepare(work, status, runId, requestKey, checkpointExecutionId, expectedDraftVersion,
                            expectedRunVersion, frozenPayload);
            return finish(operation, user, work, status);
        });
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationEntity retryRestore(UUID runId, UUID operationId, User user) {
        return retryRestore(null, null, runId, operationId, user);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOperation retryRestore(UUID runId, UUID operationId, User user, String authorization) {
        if (owner == null) {
            return DebugContinuationOperation.from(retryRestore(runId, operationId, user));
        }
        requireRights(runId, user);
        var saved = requireOperation(runId, operationId);
        if (saved.getStatus() == DebugContinuationStatus.COMMITTED) {
            return DebugContinuationOperation.from(saved);
        }
        try {
            return owner.retryRestore(runId, operationId, authorization);
        } catch (RunWorkerUnavailableException unavailable) {
            var latest = tx.readOperation(runId, operationId);
            if (sameProgress(saved, latest)) {
                throw unavailable;
            }
            return DebugContinuationOperation.from(latest);
        }
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationOperation retryOwned(RunWork work, RunStatus expectedStatus, UUID operationId, User user) {
        return DebugContinuationOperation.from(retryRestore(work, expectedStatus, work.runId(), operationId, user));
    }

    private DebugContinuationEntity retryRestore(RunWork work, RunStatus status, UUID runId, UUID operationId, User user) {
        requireRights(runId, user);
        return locks.withLock(runId, () -> {
            DebugContinuationEntity operation = requireOperation(runId, operationId);
            if (operation.getStatus() == DebugContinuationStatus.COMMITTED) return operation;
            if (operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return work == null ? dispatchPending(operation) : operation;
            if (operation.getStatus() != DebugContinuationStatus.NEEDS_RESTORE
                    && operation.getStatus() != DebugContinuationStatus.RESTORING
                    && operation.getStatus() != DebugContinuationStatus.PREPARED) {
                throw new ConflictException("CONTINUATION_NOT_RETRYABLE");
            }
            requireEligible(requireRun(runId));
            return finish(operation, user, work, status);
        });
    }

    @Transactional(readOnly = true)
    public DebugContinuationEntity current(UUID runId, User user) {
        requireRights(runId, user);
        return continuations.findLatestByRunId(runId).orElse(null);
    }

    private DebugContinuationEntity finish(DebugContinuationEntity operation, User user, RunWork work, RunStatus status) {
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED) return operation;
        if (operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return work == null ? dispatchPending(operation) : operation;
        UUID runId = operation.getRunId();
        RunEntity run = requireRun(runId);
        requireEligible(run);
        FrozenPayload payload = frozen(operation);
        UUID operationId = operation.getId();
        if (work == null) {
            tx.markRestoring(runId, operationId);
        } else {
            tx.markRestoring(work, status, runId, operationId);
        }
        try {
            workspace.restoreCheckpoint(run, payload.checkpoint());
            if (work == null) {
                tx.commit(runId, operationId, operation.getCheckpointNodeExecutionId(), user.getUsername());
            } else {
                tx.commit(work, status, runId, operationId, operation.getCheckpointNodeExecutionId(), user.getUsername());
            }
        } catch (RuntimeException ex) {
            String failureCode = ex.getMessage() != null && ex.getMessage().startsWith("WORKSPACE_MISSING")
                    ? "WORKSPACE_MISSING" : "RESTORE_FAILED";
            if (work == null) {
                tx.markNeedsRestore(runId, operationId, failureCode);
            } else {
                try {
                    tx.markNeedsRestore(work, status, runId, operationId, failureCode);
                } catch (ConflictException revoked) {
                    ex.addSuppressed(revoked);
                }
            }
            throw ex;
        }
        return work == null ? dispatchPending(requireOperation(runId, operationId)) : tx.readOperation(runId, operationId);
    }

    private DebugContinuationEntity dispatchPending(DebugContinuationEntity operation) {
        UUID runId = operation.getRunId();
        RunEntity run = requireRun(runId);
        if (operation.getDispatchEpoch() == null
                || operation.getDispatchEpoch() != run.getDebugContinuationEpoch()) {
            throw new ConflictException("CONTINUATION_NOT_RETRYABLE");
        }
        if (!workers.isQuiescent(runId) || tx.hasWorkerProgress(runId, operation.getId())) {
            return tx.markDispatched(runId, operation.getId());
        }
        if (run.getStatus() != ru.hgd.sdlc.domain.execution.RunStatus.RUNNING) {
            throw new ConflictException("CONTINUATION_NOT_RETRYABLE");
        }
        if (runtime.tryDispatchContinuationStep(runId, operation.getDispatchEpoch())) {
            return tx.markDispatched(runId, operation.getId());
        }
        return tx.markDispatchRejected(runId, operation.getId());
    }

    private void requireEligible(RunEntity run) {
        String reason = options.runUnavailableReason(run, workers.isQuiescent(run.getId()));
        if (reason != null) throw new ConflictException(reason);
    }

    private RunEntity requireRun(UUID runId) {
        return runs.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private void requireRights(UUID runId, User user) {
        authorization.requireRunOperate(runId, user);
        authorization.requireCatalogEdit(user);
    }

    private void validateRequest(String requestKey, UUID checkpointExecutionId) {
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 128 || checkpointExecutionId == null) {
            throw new ConflictException("INVALID_CONTINUATION_REQUEST");
        }
    }

    private String requestBody(UUID checkpointExecutionId, long draftVersion, long runVersion) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("checkpoint_node_execution_id", checkpointExecutionId.toString());
        fields.put("expected_draft_resource_version", draftVersion);
        fields.put("expected_run_resource_version", runVersion);
        return json.toJson(fields);
    }

    private void requireMatchingRequest(DebugContinuationEntity operation, String requestBody) {
        if (!json.parseMap(requestBody).equals(json.parseMap(frozen(operation).requestBodyJson()))) {
            throw new ConflictException("IDEMPOTENCY_KEY_REUSED");
        }
    }

    private static boolean sameProgress(DebugContinuationEntity before, DebugContinuationEntity latest) {
        return before != null && before.getStatus() == latest.getStatus()
                && Objects.equals(before.getUpdatedAt(), latest.getUpdatedAt());
    }

    private DebugContinuationEntity requireOperation(UUID runId, UUID operationId) {
        return continuations.findByIdAndRunId(operationId, runId)
                .orElseThrow(() -> new NotFoundException("Debug continuation not found: " + operationId));
    }

    private FrozenPayload frozen(DebugContinuationEntity operation) {
        return json.parse(operation.getFrozenPayloadJson(), FrozenPayload.class);
    }

    public static String overlayAiEdits(ObjectMapper mapper, String snapshotJson,
            Map<String, DebugFlowCompatibilityService.AiEdits> edits) {
        try {
            ObjectNode flow = (ObjectNode) mapper.readTree(snapshotJson);
            for (var node : flow.withArray("nodes")) {
                if (!(node instanceof ObjectNode object) || !"ai".equals(node.path("type").asText())) continue;
                var edit = edits.get(node.path("id").asText());
                if (edit == null) continue;
                object.put("instruction", edit.instruction());
                setOrRemove(mapper, object, "skill_refs", edit.skillRefs());
                setOrRemove(mapper, object, "subagent_refs", edit.subagentRefs());
            }
            return mapper.writeValueAsString(flow);
        } catch (JsonProcessingException ex) {
            throw new ConflictException("Invalid frozen run flow snapshot");
        }
    }

    private static void setOrRemove(ObjectMapper mapper, ObjectNode node, String name, List<String> refs) {
        if (refs == null) node.remove(name);
        else node.set(name, mapper.valueToTree(refs));
    }

    public record FrozenPayload(RevisitWorkspaceService.RevisitCheckpoint checkpoint,
            String snapshotJson, String requestBodyJson) {}
}
