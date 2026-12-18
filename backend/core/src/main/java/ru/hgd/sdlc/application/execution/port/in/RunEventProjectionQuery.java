package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.event.RunProjection;
import ru.hgd.sdlc.application.execution.event.RunProjectionFilter;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Orchestration read contract. The event subscriber's verified authorization scope is supplied by Control Plane. */
public interface RunEventProjectionQuery {
    Snapshot snapshot(RunProjectionFilter filter, UUID teamId);

    /** Internal fan-out reads once per batch. Team identity remains server-side. */
    List<ScopedProjection> changedRuns(Collection<UUID> ids, boolean includeAttempts);

    record ScopedProjection(RunProjection projection, UUID teamId) {}

    record Counts(long total, Map<String, Long> byStatus) {}

    record Snapshot(List<ScopedProjection> runs, Counts counts) {}
}
