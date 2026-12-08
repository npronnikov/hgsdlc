package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class RunStatusChangeLock {
    private RunStatusChangeLock() {}

    /** Acquire the schedule before the Run in the transaction that changes its status. */
    public static RunEntity lock(ExecutionRunRepository runs, ExecutionRunScheduleRepository schedules, UUID runId) {
        return lockIfPresent(runs, schedules, runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    public static Optional<RunEntity> lockIfPresent(ExecutionRunRepository runs,
            ExecutionRunScheduleRepository schedules, UUID runId) {
        UUID scheduleId = runs.findScheduleId(runId).orElse(null);
        if (scheduleId != null) {
            schedules.findByIdForUpdate(scheduleId);
        }
        return runs.findByIdForUpdate(runId).map(run -> {
            if (!Objects.equals(scheduleId, run.getScheduleId())) {
                throw new ConflictException("Run schedule changed concurrently");
            }
            return run;
        });
    }
}
