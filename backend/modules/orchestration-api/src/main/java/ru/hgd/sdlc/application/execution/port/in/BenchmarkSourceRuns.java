package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Execution facts needed to freeze and verify a production Benchmark source. */
public interface BenchmarkSourceRuns {
    record Source(UUID id, UUID projectId, String featureRequest, Instant finishedAt,
                  String flowCanonicalName, RunStatus status, boolean debugMode, RunLaunchSource launchSource,
                  Instant clearedAt, long resourceVersion, boolean benchmarkProtected, String flowSnapshotJson,
                  String launchParamsJson, String targetBranch, String workspaceRoot, String currentNodeId, String workBranch) {}

    record Repository(String alias, String targetBranch, String baseHeadSha) {}

    Optional<Source> find(UUID runId);

    /** Acquire the Run row lock for the duration of the caller's existing transaction. */
    Optional<Source> findForUpdate(UUID runId);

    List<Source> listForProject(UUID projectId);

    List<Repository> repositories(UUID runId);

    /** Protect a source from automatic cleanup within the caller's case-creation transaction. */
    void protect(UUID runId);
}
