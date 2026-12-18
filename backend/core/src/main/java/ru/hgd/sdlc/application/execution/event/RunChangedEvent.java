package ru.hgd.sdlc.application.execution.event;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** The identifier-only event shared by local Spring Events and split PostgreSQL notifications. */
public record RunChangedEvent(int schemaVersion, UUID runId, UUID projectId, long revision,
        Set<RunChangeKind> changes, Instant occurredAt) {
    public static final int SCHEMA_VERSION = 1;
    public static final String CHANNEL = "hgsdlc_run_events_v1";

    public RunChangedEvent {
        if (schemaVersion != SCHEMA_VERSION || revision < 1 || changes == null || changes.isEmpty()) {
            throw new IllegalArgumentException("Invalid Run change event");
        }
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        changes = Set.copyOf(changes);
    }
}
