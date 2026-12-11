package ru.hgd.sdlc.application.execution.port.out;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Calendar state available after the worker schema migration. */
public interface OwnedRunScheduleState {
    Instant now();

    List<UUID> dueIds(Instant now, UUID cursor, int limit);

    Instant pendingFire(UUID scheduleId);

    void setPendingFire(UUID scheduleId, Instant fireAt);
}
