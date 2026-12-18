package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.ScheduleLeadership;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class RunScheduleDispatchJob {
    private static final Logger log = LoggerFactory.getLogger(RunScheduleDispatchJob.class);

    private final ExecutionRunScheduleRepository scheduleRepository;
    private final RunScheduleService runScheduleService;
    private final ClockPort clockPort;
    private UUID cursor;
    @Autowired
    private RuntimeStartupAdmission startupAdmission;
    @Autowired(required = false)
    private OwnedRunScheduleState ownedCalendar;
    @Autowired(required = false)
    private ScheduleLeadership leadership;
    private static final int PAGE_SIZE = 50;
    private static final int MAX_PER_TICK = 200;

    public RunScheduleDispatchJob(
            ExecutionRunScheduleRepository scheduleRepository,
            RunScheduleService runScheduleService,
            ClockPort clockPort
    ) {
        this.scheduleRepository = scheduleRepository;
        this.runScheduleService = runScheduleService;
        this.clockPort = clockPort;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void electAfterStartup() {
        if (leadership != null) {
            try {
                leadership.elect();
            } catch (RuntimeException ex) {
                log.warn("schedule_initial_election_failed", ex);
            }
        }
    }

    public synchronized void dispatchDueSchedules() {
        if (startupAdmission != null && !startupAdmission.isReady()) return;
        if (ownedCalendar != null && (leadership == null || !leadership.elect())) {
            return;
        }
        Instant now = ownedCalendar == null ? clockPort.now() : ownedCalendar.now();
        for (int processed = 0; processed < MAX_PER_TICK; processed += PAGE_SIZE) {
            List<UUID> candidates = candidateIds(now);
            for (UUID scheduleId : candidates) {
                dispatchSingleScheduleSafely(scheduleId, now);
                cursor = scheduleId;
            }
            if (candidates.size() < PAGE_SIZE) {
                cursor = null;
                return;
            }
        }
    }

    public synchronized SchedulerJobResult dispatchScheduled(ScheduledJobHandler.Context invocation,
            ScheduledRunWake wake) {
        if (startupAdmission != null && !startupAdmission.isReady()) {
            return SchedulerJobResult.deferred("RUNTIME_NOT_READY");
        }
        Instant now = ownedCalendar == null ? clockPort.now() : ownedCalendar.now();
        long processed = 0;
        long created = 0;
        long skipped = 0;
        long failed = 0;
        for (int page = 0; page < MAX_PER_TICK; page += PAGE_SIZE) {
            List<UUID> candidates = candidateIds(now);
            for (UUID scheduleId : candidates) {
                if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
                try {
                    if (ownedCalendar == null) {
                        runScheduleService.dispatchDueSchedule(scheduleId, now);
                        skipped++;
                    } else {
                        switch (runScheduleService.dispatchScheduledDueSchedule(scheduleId, invocation, wake)) {
                            case CREATED -> created++;
                            case SKIPPED, DEFERRED -> skipped++;
                            case FAILED -> failed++;
                        }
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

    private List<UUID> candidateIds(Instant now) {
        if (ownedCalendar != null) {
            return ownedCalendar.dueIds(now, cursor, PAGE_SIZE);
        }
        return scheduleRepository.findDispatchCandidates(now, cursor, PageRequest.of(0, PAGE_SIZE))
                .stream().map(RunScheduleEntity::getId).toList();
    }

    private void dispatchSingleScheduleSafely(UUID scheduleId, Instant now) {
        try {
            if (ownedCalendar == null) {
                runScheduleService.dispatchDueSchedule(scheduleId, now);
            } else {
                runScheduleService.dispatchOwnedDueSchedule(scheduleId, leadership);
            }
        } catch (OptimisticLockingFailureException ex) {
            log.warn("schedule_lock_conflict schedule_id={}", scheduleId);
        } catch (RuntimeException ex) {
            log.error("schedule_dispatch_failed schedule_id={}", scheduleId, ex);
        }
    }
}
