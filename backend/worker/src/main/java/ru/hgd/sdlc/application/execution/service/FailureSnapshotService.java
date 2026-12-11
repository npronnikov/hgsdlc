package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRecoveryPort;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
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
import java.util.function.BooleanSupplier;

/** Manual, run-scoped snapshot orchestration. No DB transaction surrounds Git I/O. */
@Service
@RequiredArgsConstructor
public class FailureSnapshotService implements FailureSnapshotRecoveryPort {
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
    private RunOwnerFailureSnapshot ownerRouting;

    @Autowired
    void setDebugContinuationGuard(DebugContinuationTxService continuationTx) {
        this.continuationTx = continuationTx;
    }

    @Autowired(required = false)
    void setOwnerRouting(RunOwnerFailureSnapshot ownerRouting) {
        this.ownerRouting = ownerRouting;
    }

    public boolean isAvailable(RunEntity run, List<RunRepositoryEntity> repositories) {
        return eligible(run, repositories) && workspace.isDirectory(paths.resolveRunWorkspaceRoot(run));
    }

    public boolean isAvailable(RunEntity run, List<RunRepositoryEntity> repositories, String authorization) {
        return ownerRouting == null ? isAvailable(run, repositories)
                : eligible(run, repositories) && ownerRouting.isAvailable(run.getId(), authorization);
    }

    public Boolean availabilityForResponse(RunEntity run, List<RunRepositoryEntity> repositories,
                                           String authorization, boolean includeLiveAvailability) {
        if (ownerRouting != null && !includeLiveAvailability && eligible(run, repositories)) {
            return null;
        }
        try {
            return isAvailable(run, repositories, authorization);
        } catch (RunWorkerUnavailableException unavailable) {
            return null;
        }
    }

    public boolean availabilityOwned(UUID runId) {
        return isAvailable(getRun(runId), bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId));
    }

    private boolean eligible(RunEntity run, List<RunRepositoryEntity> repositories) {
        return run != null && run.getStatus() == RunStatus.FAILED
                && run.getPublishMode() != null && run.getPublishMode() != RunPublishMode.LOCAL
                && run.getClearedAt() == null && repositories != null
                && repositories.stream().anyMatch(repository -> hasText(repository.getRepoUrl()));
    }

    public CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String actorId) {
        validateRequestKey(requestKey);
        return locks.withLock(runId, () -> captureLocked(runId, requestKey, actorId, null));
    }

    public CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String actorId, String authorization) {
        if (ownerRouting == null) {
            return capture(runId, requestKey, actorId);
        }
        validateRequestKey(requestKey);
        var receipt = completedCapture(runId, requestKey);
        if (receipt.isPresent()) {
            return receipt.get();
        }
        try {
            return ownerRouting.capture(runId, requestKey, authorization);
        } catch (RunWorkerUnavailableException unknown) {
            return completedCapture(runId, requestKey).orElseThrow(() -> unknown);
        }
    }

    public CaptureFailureSnapshotOutcome captureOwned(OwnedRun owner, String requestKey, String actorId) {
        validateRequestKey(requestKey);
        UUID runId = owner.fence().runId();
        return locks.withLock(runId, () -> captureLocked(runId, requestKey, actorId, owner));
    }

    public FailureSnapshotResult retryPush(UUID runId, UUID operationId, String actorId) {
        return locks.withLock(runId, () -> retryPushLocked(runId, operationId, actorId, null));
    }

    public FailureSnapshotResult retryPush(UUID runId, UUID operationId, String actorId, String authorization) {
        if (ownerRouting == null) {
            return retryPush(runId, operationId, actorId);
        }
        var operation = findOperation(runId, operationId);
        ensureLocalSnapshotRetained(operation);
        var receipt = completed(operation);
        if (receipt.isPresent()) {
            return receipt.get();
        }
        try {
            return ownerRouting.retryPush(runId, operationId, authorization);
        } catch (RunWorkerUnavailableException unknown) {
            return completed(findOperation(runId, operationId)).orElseThrow(() -> unknown);
        }
    }

    public FailureSnapshotResult retryPushOwned(OwnedRun owner, UUID operationId, String actorId) {
        UUID runId = owner.fence().runId();
        return locks.withLock(runId, () -> retryPushLocked(runId, operationId, actorId, owner));
    }

    /** Recovers capture metadata from durable local pins. Push remains an authenticated user operation. */
    @Override
    public void recoverInterrupted(OwnedRun owner, UUID operationId, long expectedVersion, BooleanSupplier acceptsWork) {
        UUID runId = owner.fence().runId();
        locks.withLock(runId, () -> {
            var operation = operations.findByIdAndRunId(operationId, runId).orElse(null);
            if (!acceptsWork.getAsBoolean() || owner.status() != RunStatus.FAILED || operation == null
                    || operation.getResourceVersion() != expectedVersion || operation.getStatus() != FailureSnapshotStatus.PENDING) {
                return;
            }
            var states = parse(operation.getRepositoryStatesJson());
            if (states.values().stream().noneMatch(RepositoryState::mayHaveInterruptedCapture)) {
                return;
            }
            verifyOwner(owner);
            RunEntity run = getRun(runId);
            if (run.getStatus() != RunStatus.FAILED || run.getClearedAt() != null) {
                return;
            }
            var repositories = repositories(run, bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId));
            for (var entry : states.entrySet()) {
                if (!acceptsWork.getAsBoolean()) {
                    return;
                }
                String alias = entry.getKey();
                RepositoryState state = entry.getValue();
                if (!state.mayHaveInterruptedCapture()) {
                    continue;
                }
                if ("PENDING".equals(state.status)) {
                    states.put(alias, RepositoryState.failed(null, "CAPTURE_INTERRUPTED"));
                    operation = save(owner, operation, states);
                } else {
                    RunRepositoryWorkspace repository = repositories.get(alias);
                    if (repository == null || !workspace.isDirectory(repository.root())) {
                        continue;
                    }
                    verifyOwner(owner);
                    var pin = git.findPinnedSnapshotLocally(run, repository, operationId);
                    if (!acceptsWork.getAsBoolean()) {
                        return;
                    }
                    if (pin.isPresent()) {
                        operation = saveCaptured(owner, operation, states, alias, operation.getRequestedBy(), pin.get());
                    } else {
                        states.put(alias, RepositoryState.failed(null, "CAPTURE_INTERRUPTED"));
                        operation = save(owner, operation, states);
                    }
                }
            }
        });
    }

    private FailureSnapshotResult retryPushLocked(UUID runId, UUID operationId, String actorId, OwnedRun owner) {
        verifyOwner(owner);
        if (continuationTx != null) continuationTx.requireNoPendingGitRestore(runId);
        RunEntity run = getRun(runId);
        FailureSnapshotOperationEntity operation = findOperation(runId, operationId);
        ensureLocalSnapshotRetained(operation);
        return resumePushes(run, operation, repositories(run, bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)),
                actorId, true, owner);
    }

    private FailureSnapshotOperationEntity findOperation(UUID runId, UUID operationId) {
        return operations.findByIdAndRunId(operationId, runId)
                .orElseThrow(() -> new NotFoundException("Failure snapshot operation not found"));
    }

    private Optional<CaptureFailureSnapshotOutcome> completedCapture(UUID runId, String requestKey) {
        return operations.findByRunIdAndRequestKey(runId, requestKey).flatMap(this::completed)
                .map(CaptureFailureSnapshotOutcome::processed);
    }

    private Optional<FailureSnapshotResult> completed(FailureSnapshotOperationEntity operation) {
        return operation.getStatus() == FailureSnapshotStatus.SUCCEEDED
                ? Optional.of(result(operation, parse(operation.getRepositoryStatesJson()))) : Optional.empty();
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

    private CaptureFailureSnapshotOutcome captureLocked(UUID runId, String requestKey, String actorId, OwnedRun owner) {
        verifyOwner(owner);
        if (continuationTx != null) continuationTx.requireNoPendingGitRestore(runId);
        RunEntity run = getRun(runId);
        List<RunRepositoryEntity> selected = bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
        Map<String, RunRepositoryWorkspace> repositories = repositories(run, selected);
        Optional<FailureSnapshotOperationEntity> existing = operations.findByRunIdAndRequestKey(runId, requestKey);
        if (existing.isPresent()) {
            return CaptureFailureSnapshotOutcome.processed(
                    resumeConfirmedRequest(run, existing.get(), repositories, actorId, owner));
        }
        if (!isAvailable(run, selected)) {
            throw new ConflictException("Failure snapshot is unavailable for this run");
        }
        Optional<FailureSnapshotOperationEntity> latest = operations.findLatestByRunId(runId);
        CaptureFailureSnapshotOutcome unchanged = unchangedOutcome(run, repositories, latest);
        if (unchanged != null) {
            return unchanged;
        }
        reconcileOlderOperations(run, repositories, actorId, null, owner);
        Map<String, RepositoryState> states = new LinkedHashMap<>();
        for (String alias : repositories.keySet()) {
            states.put(alias, RepositoryState.pending());
        }
        FailureSnapshotOperationEntity proposed = FailureSnapshotOperationEntity.builder()
                .id(UUID.randomUUID()).runId(runId).requestKey(requestKey)
                .branchName("failure/" + runId).requestedBy(actorId == null ? "system" : actorId)
                .status(FailureSnapshotStatus.PENDING).repositoryStatesJson(serialize(states))
                .hasUnresolvedLocalSnapshot(true).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        FailureSnapshotOperationEntity operation = owner == null
                ? operations.createIfAbsent(proposed) : transactions.reserve(owner, proposed);
        if (!operation.getId().equals(proposed.getId())) {
            return CaptureFailureSnapshotOutcome.processed(
                    resumeConfirmedRequest(run, operation, repositories, actorId, owner));
        }

        // Capture every repository before the first remote push. A partial checkout remains visible in the result.
        for (var entry : repositories.entrySet()) {
            String alias = entry.getKey();
            RunRepositoryWorkspace repository = entry.getValue();
            states.put(alias, RepositoryState.capturing());
            operation = save(owner, operation, states);
            FailureSnapshotGitService.CaptureResult captured;
            try {
                validateCheckout(run, repository);
                captured = git.capture(run, repository, operation.getId());
            } catch (RuntimeException ex) {
                verifyOwner(owner);
                var pin = findPin(run, repository, operation.getId());
                if (pin.isEmpty()) {
                    states.put(alias, RepositoryState.failed(null, safeCode(ex)));
                    operation = save(owner, operation, states);
                    continue;
                }
                captured = pin.get();
            }
            operation = saveCaptured(owner, operation, states, alias, actorId, captured);
        }
        if (states.values().stream().noneMatch(state -> state.snapshotSha != null)) {
            throw new ConflictException("No selected repository could be captured");
        }
        FailureSnapshotResult result = pushCaptured(run, operation, repositories, states, actorId, false, owner);
        if (result.status() == FailureSnapshotStatus.SUCCEEDED || result.status() == FailureSnapshotStatus.PARTIAL) {
            // A newer verified remote tip may contain an older SHA whose earlier push was ambiguous.
            reconcileOlderOperations(run, repositories, actorId, operation.getId(), owner);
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
                                                         String actorId, OwnedRun owner) {
        ensureLocalSnapshotRetained(operation);
        FailureSnapshotResult resumed = resumePushes(run, operation, repositories, actorId, true, owner);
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
                                               boolean verifyPins, OwnedRun owner) {
        Map<String, RepositoryState> states = parse(operation.getRepositoryStatesJson());
        for (var entry : states.entrySet()) {
            String alias = entry.getKey();
            RepositoryState state = entry.getValue();
            RunRepositoryWorkspace repository = repositories.get(alias);
            if (state.mayHaveInterruptedCapture()) {
                verifyOwner(owner);
                Optional<FailureSnapshotGitService.CaptureResult> pin = repository == null
                        ? Optional.empty() : findPin(run, repository, operation.getId());
                if (pin.isPresent()) {
                    operation = saveCaptured(owner, operation, states, alias, actorId, pin.get());
                } else {
                    states.put(alias, RepositoryState.failed(null, "CAPTURE_INTERRUPTED"));
                    operation = save(owner, operation, states);
                }
            }
        }
        return pushCaptured(run, operation, repositories, states, actorId, verifyPins, owner);
    }

    private FailureSnapshotResult pushCaptured(RunEntity run, FailureSnapshotOperationEntity operation,
                                               Map<String, RunRepositoryWorkspace> repositories,
                                               Map<String, RepositoryState> states, String actorId,
                                               boolean verifyPins, OwnedRun owner) {
        for (var entry : states.entrySet()) {
            String alias = entry.getKey();
            RepositoryState state = entry.getValue();
            if (state.snapshotSha == null || "PUSHED".equals(state.status)) {
                continue;
            }
            verifyOwner(owner);
            RunRepositoryWorkspace repository = repositories.get(alias);
            if (repository == null || verifyPins && !pinMatches(run, repository, operation.getId(), state.snapshotSha)) {
                RepositoryState missing = state.withPush("FAILED", state.remoteSha, "LOCAL_SNAPSHOT_MISSING");
                if (!missing.equals(state)) {
                    states.put(alias, missing);
                    operation = save(owner, operation, states);
                }
                continue;
            }
            verifyOwner(owner);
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
                operation = transactions.pushResult(owner, operation, serialize(states), status(states), unresolved(states),
                        alias, actorId, state.snapshotSha, outcome.remoteSha(), outcome.status().name(), outcome.errorCode());
            }
        }
        return result(operation, states);
    }

    private void reconcileOlderOperations(RunEntity run, Map<String, RunRepositoryWorkspace> repositories,
                                          String actorId, UUID excludeOperationId, OwnedRun owner) {
        List<FailureSnapshotOperationEntity> pending = new ArrayList<>(operations.findUnresolvedByRunId(run.getId()));
        Collections.reverse(pending); // The repository returns newest first; push ancestors before descendants.
        for (FailureSnapshotOperationEntity older : pending) {
            if (older.getId().equals(excludeOperationId)) {
                continue;
            }
            resumePushes(run, older, repositories, actorId, true, owner);
        }
    }

    private void verifyOwner(OwnedRun owner) {
        if (owner != null) {
            transactions.verifyOwnedRun(owner);
        }
    }

    private FailureSnapshotOperationEntity save(OwnedRun owner, FailureSnapshotOperationEntity operation,
                                                 Map<String, RepositoryState> states) {
        return transactions.update(owner, operation, serialize(states), status(states), unresolved(states));
    }

    private FailureSnapshotOperationEntity saveCaptured(OwnedRun owner, FailureSnapshotOperationEntity operation,
                                                         Map<String, RepositoryState> states, String alias,
                                                         String actorId, FailureSnapshotGitService.CaptureResult capture) {
        states.put(alias, RepositoryState.captured(capture.sourceHeadSha(), capture.snapshotSha()));
        return transactions.captured(owner, operation, serialize(states), status(states), unresolved(states),
                alias, actorId, capture.sourceHeadSha(), capture.snapshotSha());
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
        boolean mayHaveInterruptedCapture() {
            return snapshotSha == null && ("PENDING".equals(status) || "CAPTURING".equals(status));
        }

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
