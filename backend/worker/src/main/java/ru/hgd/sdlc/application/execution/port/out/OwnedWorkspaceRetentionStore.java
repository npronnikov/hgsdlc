package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OwnedWorkspaceRetentionStore {
    record Candidate(UUID runId, String workspacePath, RunStatus status, Instant lastActivity, Instant clearedAt) {}

    List<Candidate> findCandidates(String workerId);

    Optional<Candidate> lockCandidate(String workerId, UUID runId, String workspacePath);

    boolean markCleared(UUID runId, Instant clearedAt);
}
