package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Bounded attempt reads for an already authorized Run context. */
public interface RunAttemptContextQueries extends RunAttemptContextViews {
    default Optional<NodeView> findAttemptView(UUID executionId, UUID runId) {
        return findByIdAndRunId(executionId, runId).map(RuntimeViewMapper::node);
    }

    default Optional<NodeView> findLatestAttemptView(UUID runId, String nodeId) {
        return findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, nodeId).map(RuntimeViewMapper::node);
    }

    default List<NodeView> findRecentAttemptViews(UUID runId, int limit) {
        return findRecentByRunIdOrderByStartedAtAsc(runId, limit).stream().map(RuntimeViewMapper::node).toList();
    }

    Optional<NodeExecutionEntity> findByIdAndRunId(UUID id, UUID runId);

    Optional<NodeExecutionEntity> findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(UUID runId, String nodeId);

    /** The most recent limit executions, oldest first within the bounded window. */
    List<NodeExecutionEntity> findRecentByRunIdOrderByStartedAtAsc(UUID runId, int limit);
}
