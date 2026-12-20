package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupQueueStatus;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WorkspaceCleanupQueue {
    enum Kind { RUN, BENCHMARK_EVIDENCE, ASSISTANT_CONVERSATION }

    record Job(String workerId, Kind kind, String targetKey, Path path) {}

    /** Locks the registered owners in worker ID order before the caller locks source rows. */
    boolean lockOwners(Collection<String> workerIds);

    /** Joins the source transaction and preserves an existing job's original path. */
    void enqueue(String workerId, Kind kind, String targetKey, Path path);

    /** Selects a bounded page in kind/key order for a single owner. */
    List<Job> pending(String workerId, Job after, int limit);

    List<WorkspaceCleanupQueueStatus> diagnostics();

    Optional<Job> find(Job key);

    void complete(Job job);

    void recordError(Job job, String reason);
}
