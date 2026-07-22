package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Instant;
import java.util.UUID;

public interface AcpProcessLifecyclePort {
    boolean hasCapacity(UUID runId);

    void ensureProcess(RunEntity run, String codingAgent);

    void stop(UUID runId, String reason);

    void suspendIdle(UUID runId);

    CleanupResult cleanupOrphan(UUID runId, Long pid, Instant startedAt, String command);

    enum CleanupResult {
        CLEANED,
        SKIPPED
    }
}
