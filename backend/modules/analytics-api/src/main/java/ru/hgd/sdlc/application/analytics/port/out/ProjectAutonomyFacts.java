package ru.hgd.sdlc.application.analytics.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Narrow completed-Run structural facts and human Gate observations; snapshots and prompts remain with their owner. */
public interface ProjectAutonomyFacts {
    boolean projectExists(UUID projectId);
    List<Run> completed(UUID projectId, Instant from, Instant to);
    List<Gate> gates(Collection<UUID> runIds);

    record Run(UUID id, String flow, boolean bypassed, int totalNodes, int inputGateCount, int approvalGateCount) {}
    record Gate(UUID runId, String kind, String status, Instant openedAt, Instant closedAt) {}
}
