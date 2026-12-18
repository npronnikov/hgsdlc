package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Bounded attempt reads for an already authorized Run context. */
public interface RunAttemptContextQueries {
    Optional<NodeExecutionEntity> findByIdAndRunId(UUID id, UUID runId);

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(UUID runId, String nodeId);

    /** The most recent limit executions, oldest first within the bounded window. */
    List<NodeExecutionEntity> findRecentByRunIdOrderByStartedAtAsc(UUID runId, int limit);
}
