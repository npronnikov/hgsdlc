package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Manual, run-scoped snapshot orchestration. No DB transaction surrounds Git I/O. */
@Service
@RequiredArgsConstructor
public class FailureSnapshotService {
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository bindings;
    private final FailureSnapshotRepository operations;
    private final FailureSnapshotGitService git;
    private final FailureSnapshotTxService transactions;
    private final RunWorkflowLockService locks;
    private final RunWorkspacePaths paths;
    private final WorkspacePort workspace;
    private final JsonPayloads json;
    private DebugContinuationTxService continuationTx;

    @org.springframework.beans.factory.annotation.Autowired
    void setDebugContinuationGuard(DebugContinuationTxService continuationTx) {
        this.continuationTx = continuationTx;
    }

    public boolean isAvailable(RunEntity run, List<RunRepositoryEntity> repositories) {
        return run != null && run.getStatus() == RunStatus.FAILED
                && run.getPublishMode() != null && run.getPublishMode() != RunPublishMode.LOCAL
                && run.getClearedAt() == null && repositories != null
                && repositories.stream().anyMatch(repository -> hasText(repository.getRepoUrl()))
                && workspace.isDirectory(paths.resolveRunWorkspaceRoot(run));
    }

    public CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String actorId) {
        validateRequestKey(requestKey);
        return locks.withLock(runId, () -> captureLocked(runId, requestKey, actorId));
    }

    public FailureSnapshotResult retryPush(UUID runId, UUID operationId, String actorId) {
        return locks.withLock(runId, () -> {
            if (continuationTx != null) continuationTx.requireNoPendingGitRestore(runId);
            RunEntity run = getRun(runId);
            FailureSnapshotOperationEntity operation = operations.findByIdAndRunId(operationId, runId)
                    .orElseThrow(() -> new NotFoundException("Failure snapshot operation not found"));
            ensureLocalSnapshotRetained(operation);
            return resumePushes(run, operation, repositories(run, bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)),
                    actorId, true);
        });
    }

    public Optional<FailureSnapshotResult> findLatest(UUID runId) {
        getRun(runId);
        return operations.findLatestByRunId(runId)
                .map(operation -> result(operation, parse(operation.getRepositoryStatesJson())));
    }

    public Optional<FailureSnapshotResult> findByRequest(UUID runId, String requestKey) {
        validateRequestKey(requestKey);
        getRun(runId);
        return operations.findByRunIdAndRequestKey(runId, requestKey)
                .map(operation -> result(operation, parse(operation.getRepositoryStatesJson())));
    }

    private CaptureFailureSnapshotOutcome captureLocked(UUID runId, String requestKey, String actorId) {
            if (continuationTx != null) continuationTx.requireNoPendingGitRestore(runId);
        RunEntity run = getRun(runId);
        List<RunRepositoryEntity> selected = bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
        Map<String, RunRepositoryWorkspace> repositories = repositories(run, selected);
        Optional<FailureSnapshotOperationEntity> existing = operations.findByRunIdAndRequestKey(runId, requestKey);
        if (existing.isPresent()) {
            return CaptureFailureSnapshotOutcome.processed(
                    resumeConfirmedRequest(run, existing.get(), repositories, actorId));
        }
        if (!isAvailable(run, selected)) {
            throw new ConflictException("Failure snapshot is unavailable for this run");
        }
        Optional<FailureSnapshotOperationEntity> latest = operations.findLatestByRunId(runId);
        CaptureFailureSnapshotOutcome unchanged = unchangedOutcome(run, repositories, latest);
        if (unchanged != null) {
            return unchanged;
        }
        reconcileOlderOperations(run, repositories, actorId, null);
        Map<String, RepositoryState> states = new LinkedHashMap<>();
        for (String alias : repositories.keySet()) {
            states.put(alias, RepositoryState.pending());
        }
        FailureSnapshotOperationEntity proposed = FailureSnapshotOperationEntity.builder()
                .id(UUID.randomUUID()).runId(runId).requestKey(requestKey)
                .branchName("failure/" + runId).requestedBy(actorId == null ? "system" : actorId)
                .status(FailureSnapshotStatus.PENDING).repositoryStatesJson(serialize(states))
                .hasUnresolvedLocalSnapshot(true).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        FailureSnapshotOperationEntity operation = operations.createIfAbsent(proposed);
        if (!operation.getId().equals(proposed.getId())) {
            return CaptureFailureSnapshotOutcome.processed(
                    resumeConfirmedRequest(run, operation, repositories, actorId));
        }

        // Capture every repository before the first remote push. A partial checkout remains visible in the result.
        for (var entry : repositories.entrySet()) {
            String alias = entry.getKey();
            RunRepositoryWorkspace repository = entry.getValue();
            states.put(alias, RepositoryState.capturing());
            operation = save(operation, states);
            try {
                validateCheckout(run, repository);
                FailureSnapshotGitService.CaptureResult captured = git.capture(run, repository, operation.getId());
                states.put(alias, RepositoryState.captured(captured.sourceHeadSha(), captured.snapshotSha()));
                operation = transactions.captured(operation, serialize(states), status(states), unresolved(states),
                        alias, actorId, captured.sourceHeadSha(), captured.snapshotSha());
            } catch (RuntimeException ex) {
                Optional<FailureSnapshotGitService.CaptureResult> pin = findPin(run, repository, operation.getId());
                if (pin.isPresent()) {
                    var captured = pin.get();
                    states.put(alias, RepositoryState.captured(captured.sourceHeadSha(), captured.snapshotSha()));
                    operation = transactions.captured(operation, serialize(states), status(states), unresolved(states),
                            alias, actorId, captured.sourceHeadSha(), captured.snapshotSha());
                } else {
                    states.put(alias, RepositoryState.failed(null, safeCode(ex)));
                    operation = save(operation, states);
                }
            }
        }
        if (states.values().stream().noneMatch(state -> state.snapshotSha != null)) {
            throw new ConflictException("No selected repository could be captured");
        }
        FailureSnapshotResult result = pushCaptured(run, operation, repositories, states, actorId, false);
        if (result.status() == FailureSnapshotStatus.SUCCEEDED || result.status() == FailureSnapshotStatus.PARTIAL) {
            // A newer verified remote tip may contain an older SHA whose earlier push was ambiguous.
            reconcileOlderOperations(run, repositories, actorId, operation.getId());
        }
        return CaptureFailureSnapshotOutcome.processed(result);
    }

    private CaptureFailureSnapshotOutcome unchangedOutcome(RunEntity run,
            Map<String, RunRepositoryWorkspace> repositories,
            Optional<FailureSnapshotOperationEntity> latest) {
        if (repositories.isEmpty()) {
            return null;
        }
        Map<String, RepositoryState> states = latest.map(operation -> parse(operation.getRepositoryStatesJson()))
                .orElseGet(Map::of);
        if (latest.isPresent() && !states.keySet().equals(repositories.keySet())) {
            return null;
        }
        if (latest.isPresent() && (latest.orElseThrow().getStatus() != FailureSnapshotStatus.SUCCEEDED
                || states.values().stream().anyMatch(state -> !"PUSHED".equals(state.status)
                || !"PUSHED".equals(state.pushStatus) || state.snapshotSha == null))) {
            // A new request key must reserve its own operation. Retry of this operation is keyed by its original key.
            return null;
        }
        boolean allSameAsHead = true;
        boolean allSameAsBase = true;
        boolean allSameAsSnapshot = latest.isPresent();
        for (var entry : repositories.entrySet()) {
            RunRepositoryWorkspace repository = entry.getValue();
            if (!hasText(repository.repoUrl()) || !workspace.isDirectory(repository.root())) {
                return null;
            }
            RepositoryState state = states.get(entry.getKey());
            String snapshotSha = state == null ? null : state.snapshotSha;
            FailureSnapshotGitService.CurrentTreeComparison comparison;
            try {
                comparison = git.compareCurrentTree(run, repository, snapshotSha);
            } catch (FailureSnapshotGitService.SnapshotException ex) {
                if ("FAILURE_SNAPSHOT_CHECKOUT_INVALID".equals(ex.errorCode())) {
                    return null;
                }
                if ("FAILURE_SNAPSHOT_LOCAL_MISSING".equals(ex.errorCode())) {
                    throw new ConflictException("Local failure snapshot is missing");
                }
                throw ex;
            }
            if (comparison == null) {
                return null;
            }
            allSameAsHead &= comparison.sameAsHead();
            allSameAsBase &= comparison.sameAsBase();
            allSameAsSnapshot &= comparison.sameAsSnapshot();
        }
        if (latest.isEmpty()) {
            // Committed-but-unpublished work (for example an approval commit) keeps the tree equal to HEAD
            // while differing from the run baseline; such a snapshot publishes the work branch history.
            return allSameAsHead && allSameAsBase ? CaptureFailureSnapshotOutcome.nothingToSave() : null;
        }
        if (!allSameAsSnapshot) {
            return null;
        }
        FailureSnapshotOperationEntity operation = latest.orElseThrow();
        return CaptureFailureSnapshotOutcome.alreadyPushed(result(operation, states));
    }

    private FailureSnapshotResult resumeConfirmedRequest(RunEntity run, FailureSnapshotOperationEntity operation,
                                                         Map<String, RunRepositoryWorkspace> repositories,
                                                         String actorId) {
        ensureLocalSnapshotRetained(operation);
        FailureSnapshotResult resumed = resumePushes(run, operation, repositories, actorId, true);
        if (resumed.repositories().stream().noneMatch(repository -> repository.snapshotSha() != null)
                && resumed.repositories().stream().noneMatch(repository ->
                "CAPTURE_INTERRUPTED".equals(repository.errorCode()))) {
            throw new ConflictException("No selected repository could be captured");
        }
        return resumed;
    }

    private void ensureLocalSnapshotRetained(FailureSnapshotOperationEntity operation) {
        if (!operation.isHasUnresolvedLocalSnapshot() && operation.getStatus() != FailureSnapshotStatus.SUCCEEDED
                && parse(operation.getRepositoryStatesJson()).values().stream().anyMatch(state ->
                "LOCAL_SNAPSHOT_EXPIRED".equals(state.errorCode)
                        || "LOCAL_SNAPSHOT_DISCARDED_LOW_SPACE".equals(state.errorCode))) {
            throw new ConflictException("Local failure snapshot was discarded by workspace cleanup");
        }
    }

    private FailureSnapshotResult resumePushes(RunEntity run, FailureSnapshotOperationEntity operation,
                                               Map<String, RunRepositoryWorkspace> repositories, String actorId,
                                               boolean verifyPins) {
        Map<String, RepositoryState> states = parse(operation.getRepositoryStatesJson());
        for (var entry : states.entrySet()) {
            String alias = entry.getKey();
            RepositoryState state = entry.getValue();
            RunRepositoryWorkspace repository = repositories.get(alias);
            if (state.snapshotSha == null && ("PENDING".equals(state.status) || "CAPTURING".equals(state.status))) {
                Optional<FailureSnapshotGitService.CaptureResult> pin = repository == null
                        ? Optional.empty() : findPin(run, repository, operation.getId());
                if (pin.isPresent()) {
                    var captured = pin.get();
                    states.put(alias, RepositoryState.captured(captured.sourceHeadSha(), captured.snapshotSha()));
                    operation = transactions.captured(operation, serialize(states), status(states), unresolved(states),
                            alias, actorId, captured.sourceHeadSha(), captured.snapshotSha());
                } else {
                    states.put(alias, RepositoryState.failed(null, "CAPTURE_INTERRUPTED"));
                    operation = save(operation, states);
                }
            }
        }
        return pushCaptured(run, operation, repositories, states, actorId, verifyPins);
    }

    private FailureSnapshotResult pushCaptured(RunEntity run, FailureSnapshotOperationEntity operation,
                                               Map<String, RunRepositoryWorkspace> repositories,
                                               Map<String, RepositoryState> states, String actorId,
                                               boolean verifyPins) {
        for (var entry : states.entrySet()) {
            String alias = entry.getKey();
            RepositoryState state = entry.getValue();
            if (state.snapshotSha == null || "PUSHED".equals(state.status)) {
                continue;
            }
            RunRepositoryWorkspace repository = repositories.get(alias);
            if (repository == null || verifyPins && !pinMatches(run, repository, operation.getId(), state.snapshotSha)) {
                RepositoryState missing = state.withPush("FAILED", state.remoteSha, "LOCAL_SNAPSHOT_MISSING");
                if (!missing.equals(state)) {
                    states.put(alias, missing);
                    operation = save(operation, states);
                }
                continue;
            }
            FailureSnapshotGitService.PushOutcome outcome;
            try {
                outcome = git.pushAndVerify(run, repository, state.snapshotSha);
            } catch (RuntimeException ex) {
                outcome = new FailureSnapshotGitService.PushOutcome(
                        FailureSnapshotGitService.PushStatus.UNVERIFIED, null, safeCode(ex));
            }
            RepositoryState next = state.withPush(outcome.status().name(), outcome.remoteSha(), outcome.errorCode());
            if (!next.equals(state)) {
                states.put(alias, next);
                operation = transactions.pushResult(operation, serialize(states), status(states), unresolved(states),
                        alias, actorId, state.snapshotSha, outcome.remoteSha(), outcome.status().name(), outcome.errorCode());
            }
        }
        return result(operation, states);
    }

    private void reconcileOlderOperations(RunEntity run, Map<String, RunRepositoryWorkspace> repositories,
                                          String actorId, UUID excludeOperationId) {
        List<FailureSnapshotOperationEntity> pending = new ArrayList<>(operations.findUnresolvedByRunId(run.getId()));
        Collections.reverse(pending); // The repository returns newest first; push ancestors before descendants.
        for (FailureSnapshotOperationEntity older : pending) {
            if (older.getId().equals(excludeOperationId)) {
                continue;
            }
            resumePushes(run, older, repositories, actorId, true);
        }
    }

    private FailureSnapshotOperationEntity save(FailureSnapshotOperationEntity operation,
                                                Map<String, RepositoryState> states) {
        return transactions.update(operation, serialize(states), status(states), unresolved(states));
    }

    private boolean pinMatches(RunEntity run, RunRepositoryWorkspace repository, UUID operationId, String sha) {
        return findPin(run, repository, operationId)
                .map(pin -> sha.equals(pin.snapshotSha())).orElse(false);
    }

    private Optional<FailureSnapshotGitService.CaptureResult> findPin(RunEntity run,
                                                                        RunRepositoryWorkspace repository,
                                                                        UUID operationId) {
        if (!workspace.isDirectory(repository.root())) {
            return Optional.empty();
        }
        try {
            return git.findPinnedSnapshot(run, repository, operationId);
        } catch (RuntimeException ex) {
            try {
                return git.findPinnedSnapshotLocally(run, repository, operationId);
            } catch (RuntimeException ignored) {
                return Optional.empty();
            }
        }
    }

    private void validateCheckout(RunEntity run, RunRepositoryWorkspace repository) {
        if (!hasText(repository.repoUrl()) || !workspace.isDirectory(repository.root())) {
            throw new FailureSnapshotGitService.SnapshotException("FAILURE_SNAPSHOT_CHECKOUT_MISSING",
                    "Repository checkout or remote is missing");
        }
        git.validateCheckout(run, repository);
    }

    private RunEntity getRun(UUID runId) {
        return runs.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private Map<String, RunRepositoryWorkspace> repositories(RunEntity run, List<RunRepositoryEntity> selected) {
        Map<String, RunRepositoryWorkspace> result = new LinkedHashMap<>();
        Path runRoot = paths.resolveRunWorkspaceRoot(run);
        for (RunRepositoryEntity binding : selected) {
            result.put(binding.getAlias(), new RunRepositoryWorkspace(run.getId(), binding.getAlias(),
                    runRoot.resolve(binding.getAlias()).toAbsolutePath().normalize(), binding.getRepoUrl(),
                    binding.getTargetBranch(), binding.getWorkBranch(), binding.getBaseHeadSha()));
        }
        return result;
    }

    private void validateRequestKey(String key) {
        try {
            if (key == null || !UUID.fromString(key).toString().equals(key)) {
                throw new IllegalArgumentException("Invalid UUID");
            }
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Idempotency-Key must be a UUID");
        }
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String safeCode(RuntimeException exception) {
        return exception instanceof FailureSnapshotGitService.SnapshotException snapshot
                ? snapshot.errorCode() : "FAILURE_SNAPSHOT_FAILED";
    }

    private FailureSnapshotStatus status(Map<String, RepositoryState> states) {
        if (states.values().stream().anyMatch(state -> "PENDING".equals(state.status)
                || "CAPTURING".equals(state.status) || "CAPTURED".equals(state.status))) {
            return FailureSnapshotStatus.PENDING;
        }
        long pushed = states.values().stream().filter(state -> "PUSHED".equals(state.status)).count();
        if (pushed == states.size() && pushed > 0) return FailureSnapshotStatus.SUCCEEDED;
        if (pushed > 0) return FailureSnapshotStatus.PARTIAL;
        return FailureSnapshotStatus.FAILED;
    }

    private boolean unresolved(Map<String, RepositoryState> states) {
        return states.values().stream().anyMatch(state -> "PENDING".equals(state.status)
                || "CAPTURING".equals(state.status)
                || state.snapshotSha != null && !"PUSHED".equals(state.status)
                && !"LOCAL_SNAPSHOT_MISSING".equals(state.errorCode));
    }

    private String serialize(Map<String, RepositoryState> states) {
        Map<String, Object> serialized = new LinkedHashMap<>();
        states.forEach((alias, state) -> {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("status", state.status);
            fields.put("source_head_sha", state.sourceHeadSha);
            fields.put("snapshot_sha", state.snapshotSha);
            fields.put("remote_sha", state.remoteSha);
            fields.put("push_status", state.pushStatus);
            fields.put("error_code", state.errorCode);
            serialized.put(alias, fields);
        });
        return json.toJson(serialized);
    }

    private Map<String, RepositoryState> parse(String raw) {
        Map<String, RepositoryState> states = new LinkedHashMap<>();
        json.parseMap(raw).forEach((alias, value) -> {
            if (!(value instanceof Map<?, ?> fields)) {
                throw new ValidationException("Invalid failure snapshot repository state");
            }
            states.put(alias, new RepositoryState(string(fields.get("status")),
                    string(fields.get("source_head_sha")), string(fields.get("snapshot_sha")),
                    string(fields.get("remote_sha")), string(fields.get("push_status")),
                    string(fields.get("error_code"))));
        });
        return states;
    }

    private String string(Object value) { return value == null ? null : value.toString(); }

    private FailureSnapshotResult result(FailureSnapshotOperationEntity operation,
                                         Map<String, RepositoryState> states) {
        List<FailureSnapshotResult.RepositoryResult> repositories = states.entrySet().stream()
                .map(entry -> new FailureSnapshotResult.RepositoryResult(entry.getKey(),
                        entry.getValue().snapshotSha, entry.getValue().remoteSha,
                        entry.getValue().pushStatus, entry.getValue().errorCode)).toList();
        return new FailureSnapshotResult(operation.getId(), operation.getBranchName(), operation.getStatus(), repositories);
    }

    private record RepositoryState(String status, String sourceHeadSha, String snapshotSha,
                                   String remoteSha, String pushStatus, String errorCode) {
        static RepositoryState pending() { return new RepositoryState("PENDING", null, null, null, null, null); }
        static RepositoryState capturing() { return new RepositoryState("CAPTURING", null, null, null, null, null); }
        static RepositoryState captured(String source, String sha) {
            return new RepositoryState("CAPTURED", source, sha, null, "PENDING", null);
        }
        static RepositoryState failed(String sha, String code) {
            return new RepositoryState("FAILED", null, sha, null, "FAILED", code);
        }
        RepositoryState withPush(String outcome, String remote, String error) {
            return new RepositoryState("PUSHED".equals(outcome) ? "PUSHED" : "FAILED", sourceHeadSha,
                    snapshotSha, remote, outcome, error);
        }
    }
}
