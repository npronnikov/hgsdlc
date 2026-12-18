package ru.hgd.sdlc.application.execution.support;

import jakarta.persistence.OptimisticLockException;
import org.springframework.dao.OptimisticLockingFailureException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Locale;
import java.util.UUID;

public final class RunScheduleStatus {
    private RunScheduleStatus() {}

    public static void updateLastRunStatus(
            ExecutionRunScheduleRepository schedules, RunEntity run, ClockPort clock) {
        UUID scheduleId = run.getScheduleId();
        if (scheduleId == null || run.getId() == null || run.getStatus() == null) {
            return;
        }
        try {
            schedules.updateLastRunStatusIfLastRunMatches(scheduleId, run.getId(),
                    run.getStatus().name().toLowerCase(Locale.ROOT), clock.now());
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            // Bulk updates flush pending Run/gate changes; preserve their conflict contract.
            throw new ConflictException("Run state changed concurrently");
        }
    }
}
