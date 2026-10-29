package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;

import java.util.List;
import java.util.UUID;

/** Persisted outcome of one confirmed failure snapshot request. */
public record FailureSnapshotResult(
        UUID operationId,
        String branch,
        FailureSnapshotStatus status,
        List<RepositoryResult> repositories
) {
    public record RepositoryResult(
            String alias,
            String snapshotSha,
            String remoteSha,
            String pushStatus,
            String errorCode
    ) {
    }
}
