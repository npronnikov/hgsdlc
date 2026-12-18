package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;

import java.time.Instant;
import java.util.UUID;

public interface AcpProcessLifecyclePort {
    boolean hasCapacity(UUID runId);

    boolean reserveRunSlot(UUID runId);

    void releaseRunSlot(UUID runId);

    boolean tryAcquireGateAskProcess(UUID runId);

    void releaseGateAskProcess(UUID runId);

    boolean reserveBenchmarkSlot(UUID owner);

    void releaseBenchmarkSlot(UUID owner);

    void setBenchmarkJudgePending(boolean pending);

    void ensureProcess(AcpRunLaunch run, String codingAgent);

    void stop(UUID runId, String reason);

    void suspendIdle(UUID runId);

    /**
     * Terminate a leftover agent process and persist pid=null + {@code resultStatus} on a
     * FRESH read of the run row. The caller must NOT save its own snapshot afterwards —
     * the port's save bumps @Version and the caller's copy is stale by definition
     * (deterministic OptimisticLockingFailureException; transaction audit, defect H2).
     */
    CleanupResult cleanupOrphan(UUID runId, Long pid, Instant startedAt, String command,
                                AcpProcessStatus resultStatus);

    enum CleanupResult {
        CLEANED,
        SKIPPED
    }
}
