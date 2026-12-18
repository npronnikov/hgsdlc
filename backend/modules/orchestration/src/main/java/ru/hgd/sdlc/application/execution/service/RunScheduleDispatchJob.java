package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class RunScheduleDispatchJob {
    private static final Logger log = LoggerFactory.getLogger(RunScheduleDispatchJob.class);

    private static final int PAGE_SIZE = 50;
    private static final int MAX_PER_TICK = 200;

    private final RunScheduleService runScheduleService;
    private final OwnedRunScheduleState ownedCalendar;
    private final RuntimeStartupAdmission startupAdmission;
    private UUID cursor;

    public RunScheduleDispatchJob(RunScheduleService runScheduleService, OwnedRunScheduleState ownedCalendar,
            RuntimeStartupAdmission startupAdmission) {
        this.runScheduleService = runScheduleService;
        this.ownedCalendar = ownedCalendar;
        this.startupAdmission = startupAdmission;
    }

    public synchronized SchedulerJobResult dispatchScheduled(ScheduledJobHandler.Context invocation,
            ScheduledRunWake wake) {
        if (!startupAdmission.isReady()) {
            return SchedulerJobResult.deferred("RUNTIME_NOT_READY");
        }
        Instant now = ownedCalendar.now();
        long processed = 0;
        long created = 0;
        long skipped = 0;
        long failed = 0;
        for (int page = 0; page < MAX_PER_TICK; page += PAGE_SIZE) {
            List<UUID> candidates = ownedCalendar.dueIds(now, cursor, PAGE_SIZE);
            for (UUID scheduleId : candidates) {
                if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
                try {
                    switch (runScheduleService.dispatchScheduledDueSchedule(scheduleId, invocation, wake)) {
                        case CREATED -> created++;
                        case SKIPPED, DEFERRED -> skipped++;
                        case FAILED -> failed++;
                    }
                } catch (SchedulerLeaseLostException lost) {
                    throw lost;
                } catch (RuntimeException problem) {
                    failed++;
                    log.warn("schedule_dispatch_failed schedule_id={}", scheduleId, problem);
                }
                processed++;
                cursor = scheduleId;
            }
            if (candidates.size() < PAGE_SIZE) {
                cursor = null;
                break;
            }
        }
        return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(processed, created, skipped, failed));
    }

}
