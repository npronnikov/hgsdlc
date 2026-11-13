package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.UUID;

public record RunCleanupCandidate(
        UUID id,
        RunStatus status,
        Instant createdAt,
        Instant queuedAt,
        Instant startedAt,
        Instant finishedAt,
        String workspaceRoot,
        boolean benchmarkProtected
) {
    public RunCleanupCandidate(UUID id, RunStatus status, Instant createdAt, Instant queuedAt,
                               Instant startedAt, Instant finishedAt, String workspaceRoot) {
        this(id, status, createdAt, queuedAt, startedAt, finishedAt, workspaceRoot, false);
    }
}
