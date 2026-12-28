package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shared representation of the durable snapshot receipt and its per-repository state. */
public final class FailureSnapshotStates {
    private FailureSnapshotStates() {
    }

    public static String defaultBranch(UUID runId) {
        return "failure/" + runId;
    }

    public static String targetBranch(UUID runId, String branch) {
        return branch == null || branch.isBlank() ? defaultBranch(runId) : branch;
    }

    public static void requireSameBranch(FailureSnapshotOperationEntity operation, String branch) {
        if (!operation.getBranchName().equals(branch)) {
            throw new ConflictException("Idempotency-Key already used for a different snapshot branch");
        }
    }

    public static boolean eligible(RunEntity run, List<RunRepositoryEntity> repositories) {
        return run != null && eligibleRun(run.getStatus(), run.getPublishMode(), run.getClearedAt())
                && repositories != null
                && repositories.stream().anyMatch(repository -> repository.getRepoUrl() != null && !repository.getRepoUrl().isBlank());
    }

    public static boolean eligible(RunView run, List<RepositoryView> repositories) {
        return run != null && eligibleRun(run.status(), run.publishMode(), run.clearedAt())
                && repositories != null
                && repositories.stream().anyMatch(repository -> repository.repoUrl() != null && !repository.repoUrl().isBlank());
    }

    private static boolean eligibleRun(RunStatus status, RunPublishMode publishMode, Instant clearedAt) {
        return status == RunStatus.FAILED && publishMode != null && publishMode != RunPublishMode.LOCAL && clearedAt == null;
    }

    public static void ensureLocalSnapshotRetained(JsonPayloads json, FailureSnapshotOperationEntity operation) {
        if (!operation.isHasUnresolvedLocalSnapshot() && operation.getStatus() != FailureSnapshotStatus.SUCCEEDED
                && parse(json, operation.getRepositoryStatesJson()).values().stream().anyMatch(state ->
                "LOCAL_SNAPSHOT_EXPIRED".equals(state.errorCode)
                        || "LOCAL_SNAPSHOT_DISCARDED_LOW_SPACE".equals(state.errorCode))) {
            throw new ConflictException("Local failure snapshot was discarded by workspace cleanup");
        }
    }

    public static void validateRequestKey(String key) {
        try {
            if (key == null || !UUID.fromString(key).toString().equals(key)) {
                throw new IllegalArgumentException("Invalid UUID");
            }
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Idempotency-Key must be a UUID");
        }
    }

    public static Map<String, RepositoryState> parse(JsonPayloads json, String raw) {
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

    private static String string(Object value) { return value == null ? null : value.toString(); }

    public static FailureSnapshotResult result(FailureSnapshotOperationEntity operation,
                                         Map<String, RepositoryState> states) {
        List<FailureSnapshotResult.RepositoryResult> repositories = states.entrySet().stream()
                .map(entry -> new FailureSnapshotResult.RepositoryResult(entry.getKey(),
                        entry.getValue().snapshotSha, entry.getValue().remoteSha,
                        entry.getValue().pushStatus, entry.getValue().errorCode)).toList();
        return new FailureSnapshotResult(operation.getId(), operation.getBranchName(), operation.getStatus(), repositories);
    }

    public record RepositoryState(String status, String sourceHeadSha, String snapshotSha,
                                   String remoteSha, String pushStatus, String errorCode) {
        public boolean mayHaveInterruptedCapture() {
            return snapshotSha == null && ("PENDING".equals(status) || "CAPTURING".equals(status));
        }

        public static RepositoryState pending() { return new RepositoryState("PENDING", null, null, null, null, null); }
        public static RepositoryState capturing() { return new RepositoryState("CAPTURING", null, null, null, null, null); }
        public static RepositoryState captured(String source, String sha) {
            return new RepositoryState("CAPTURED", source, sha, null, "PENDING", null);
        }
        public static RepositoryState failed(String sha, String code) {
            return new RepositoryState("FAILED", null, sha, null, "FAILED", code);
        }
        public RepositoryState withPush(String outcome, String remote, String error) {
            return new RepositoryState("PUSHED".equals(outcome) ? "PUSHED" : "FAILED", sourceHeadSha,
                    snapshotSha, remote, outcome, error);
        }
    }
}
