package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerQueries;
import ru.hgd.sdlc.application.execution.port.in.OwnedRunWorkspaceQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface RunWorkerQueueRepository extends OwnedRunWorkspaceQueries, RunOwnerQueries {
    record DueRun(UUID runId, Instant createdAt, int priority) {}

    record OwnedRun(RunWork fence, RunStatus status) {}

    record DispatchableRun(RunWork fence, Stage stage) {
        public enum Stage { CREATED, QUEUED, WAITING_PUBLISH, WAITING_EXTERNAL_GATE, STOPPING }
    }

    Optional<DispatchableRun> findDispatchable(Identity owner, UUID runId);

    /** Locks the worker, optional schedule and Run in the caller's transaction. */
    boolean lockForTransition(RunWork fence, RunStatus expectedStatus);

    /** Locks the same transition fence while requiring the current worker to remain STARTING. */
    boolean lockForStartupTransition(RunWork fence, RunStatus expectedStatus);

    List<OwnedRun> findInterruptedRuns(Identity owner, UUID afterRunId, int limit);

    List<OwnedRun> findShutdownRuns(Identity owner, UUID afterRunId, int limit);

    List<OwnedRun> findOperatorShutdownRuns(Identity owner, UUID afterRunId, int limit);

    List<OwnedRun> findInterruptedDebugRestores(Identity owner, UUID afterRunId, int limit);

    List<RunWork> findOwnedAwaitingMerge(Identity owner, UUID afterRunId, int limit);

    List<RunWork> findOwnedDueExternalGatePolls(Identity owner, UUID afterRunId, int limit);

    List<DueRun> findDueOwned(String workerId, DueRun after, int limit);

    Map<String, Long> countReadyByWorker(Collection<String> workerIds);
}
