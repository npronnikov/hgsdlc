package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.ScheduleLaunchOutcome;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.time.Instant;

/**
 * Отдельная граница фиксации исхода запуска расписания (O01, design §6):
 * диагностика пишется в собственной транзакции (REQUIRES_NEW), а не в
 * транзакции, которая могла стать rollback-only из-за вложенного createRun.
 * Окно фиксируется до createRun. Диагностика записывается с версией snapshot,
 * по которому принималось решение, без перезаписи конкурентных изменений.
 */
@Service
public class RunScheduleOutcomeTxService {

    private final ExecutionRunScheduleRepository scheduleRepository;

    public RunScheduleOutcomeTxService(ExecutionRunScheduleRepository scheduleRepository) {
        this.scheduleRepository = scheduleRepository;
    }

    /** Commit the window before any launch side effects; a losing claim must not create a run. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunScheduleEntity advance(RunScheduleEntity schedule, Instant lastFireAt,
                                     Instant nextFireAt, boolean queueOnePending, Instant now) {
        schedule = currentVersion(schedule);
        schedule.setLastFireAt(lastFireAt);
        schedule.setNextFireAt(nextFireAt);
        schedule.setQueueOnePending(queueOnePending);
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    /** Only the version that made the decision may receive its outcome. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunScheduleEntity record(RunScheduleEntity schedule, ScheduleLaunchOutcome outcome, Instant now) {
        schedule = currentVersion(schedule);
        if (outcome.created()) {
            schedule.setLastRunId(outcome.runId());
            schedule.setLastRunStatus(outcome.runStatus());
            schedule.setLastLaunchErrorCode(null);
            schedule.setLastLaunchErrorJson(null);
        } else {
            schedule.setLastRunStatus("failed_to_create");
            schedule.setLastLaunchErrorCode(outcome.errorCode());
            schedule.setLastLaunchErrorJson(outcome.errorJson());
        }
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    private RunScheduleEntity currentVersion(RunScheduleEntity expected) {
        RunScheduleEntity current = scheduleRepository.findById(expected.getId())
                .orElseThrow(() -> new OptimisticLockingFailureException("Schedule was removed concurrently"));
        if (current.getResourceVersion() != expected.getResourceVersion()) {
            throw new OptimisticLockingFailureException("Schedule was modified concurrently");
        }
        return current;
    }
}
