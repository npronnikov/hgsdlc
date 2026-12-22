package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Execution facts for process admission and legacy fixture telemetry. Managed process writes use the owner fence. */
public interface WorkerRunProcessState {
    record RunState(RunStatus status, RunLaunchSource launchSource, boolean cleared) {}

    Optional<RunState> find(UUID runId);

    void recordUnmanaged(UUID runId, AcpProcessStatus status, Long pid, Instant startedAt, Instant lastSeenAt,
                         String command);

    void clearUnmanaged(UUID runId, AcpProcessStatus status, Instant lastSeenAt);
}
