package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Detached and bounded attempt reads for an already authorized Run context. */
public interface RunAttemptContextViews {
    Optional<NodeView> findAttemptView(UUID executionId, UUID runId);
    Optional<NodeView> findLatestAttemptView(UUID runId, String nodeId);
    List<NodeView> findRecentAttemptViews(UUID runId, int limit);
}
