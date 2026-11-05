package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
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
        requireRights(runId, user);
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 128 || checkpointExecutionId == null) {
            throw new ConflictException("INVALID_CONTINUATION_REQUEST");
        }
        return locks.withLock(runId, () -> {
            Map<String, Object> requestFields = new LinkedHashMap<>();
            requestFields.put("checkpoint_node_execution_id", checkpointExecutionId.toString());
            requestFields.put("expected_draft_resource_version", expectedDraftVersion);
            requestFields.put("expected_run_resource_version", expectedRunVersion);
            String requestBody = json.toJson(requestFields);
            var existing = continuations.findByRunIdAndRequestKey(runId, requestKey);
            if (existing.isPresent()) {
                FrozenPayload payload = frozen(existing.get());
                if (!json.parseMap(requestBody).equals(json.parseMap(payload.requestBodyJson()))) {
                    throw new ConflictException("IDEMPOTENCY_KEY_REUSED");
                }
                return finish(existing.get(), user);
            }
            tx.requireNoPendingIntent(runId);
            RunEntity run = requireRun(runId);
            if (run.getResourceVersion() != expectedRunVersion) throw new ConflictException("RUN_VERSION_CHANGED");
            requireEligible(run);
            var edits = compatibility.check(run, expectedDraftVersion);
            var checkpoint = workspace.verifyCheckpoint(run, checkpointExecutionId);
            String snapshot = overlayAiEdits(mapper, run.getFlowSnapshotJson(), edits.aiEdits());
            var payload = new FrozenPayload(checkpoint, snapshot, requestBody);
            DebugContinuationEntity operation = tx.prepare(runId, requestKey, checkpointExecutionId,
                    expectedDraftVersion, expectedRunVersion, json.toJson(payload));
            return finish(operation, user);
        });
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DebugContinuationEntity retryRestore(UUID runId, UUID operationId, User user) {
        requireRights(runId, user);
        return locks.withLock(runId, () -> {
            DebugContinuationEntity operation = continuations.findByIdAndRunId(operationId, runId)
                    .orElseThrow(() -> new NotFoundException("Debug continuation not found: " + operationId));
            if (operation.getStatus() == DebugContinuationStatus.COMMITTED) return operation;
            if (operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return dispatchPending(operation);
            if (operation.getStatus() != DebugContinuationStatus.NEEDS_RESTORE
                    && operation.getStatus() != DebugContinuationStatus.RESTORING
                    && operation.getStatus() != DebugContinuationStatus.PREPARED) {
                throw new ConflictException("CONTINUATION_NOT_RETRYABLE");
            }
            requireEligible(requireRun(runId));
            return finish(operation, user);
        });
    }

    @Transactional(readOnly = true)
    public DebugContinuationEntity current(UUID runId, User user) {
        requireRights(runId, user);
        return continuations.findLatestByRunId(runId).orElse(null);
    }

    private DebugContinuationEntity finish(DebugContinuationEntity operation, User user) {
        if (operation.getStatus() == DebugContinuationStatus.COMMITTED) return operation;
        if (operation.getStatus() == DebugContinuationStatus.NEEDS_DISPATCH) return dispatchPending(operation);
        UUID runId = operation.getRunId();
        RunEntity run = requireRun(runId);
        requireEligible(run);
        FrozenPayload payload = frozen(operation);
        tx.markRestoring(runId, operation.getId());
        try {
            workspace.restoreCheckpoint(run, payload.checkpoint());
            tx.commit(runId, operation.getId(), operation.getCheckpointNodeExecutionId(), user.getUsername());
        } catch (RuntimeException ex) {
            String failureCode = ex.getMessage() != null && ex.getMessage().startsWith("WORKSPACE_MISSING")
                    ? "WORKSPACE_MISSING" : "RESTORE_FAILED";
            tx.markNeedsRestore(runId, operation.getId(), failureCode);
            throw ex;
        }
        return dispatchPending(continuations.findByIdAndRunId(operation.getId(), runId).orElseThrow());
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
