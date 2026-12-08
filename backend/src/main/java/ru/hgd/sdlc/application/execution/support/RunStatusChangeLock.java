package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Objects;
import java.util.UUID;

public final class RunStatusChangeLock {
    private RunStatusChangeLock() {}

    /** Acquire the schedule before the Run in the transaction that changes its status. */
    public static RunEntity lock(ExecutionRunRepository runs, ExecutionRunScheduleRepository schedules, UUID runId) {
        var scheduleId = runs.findScheduleId(runId);
        scheduleId.ifPresent(schedules::findByIdForUpdate);
        var run = runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (!Objects.equals(scheduleId.orElse(null), run.getScheduleId())) {
            throw new ConflictException("Run schedule changed concurrently");
        }
        return run;
    }
}
