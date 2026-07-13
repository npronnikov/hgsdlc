package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.time.Instant;
import java.util.List;

@Service
public class RunScheduleDispatchJob {
    private static final Logger log = LoggerFactory.getLogger(RunScheduleDispatchJob.class);

    private final ExecutionRunScheduleRepository scheduleRepository;
    private final RunScheduleService runScheduleService;
    private final ClockPort clockPort;

    public RunScheduleDispatchJob(
            ExecutionRunScheduleRepository scheduleRepository,
            RunScheduleService runScheduleService,
            ClockPort clockPort
    ) {
        this.scheduleRepository = scheduleRepository;
        this.runScheduleService = runScheduleService;
        this.clockPort = clockPort;
    }

    @Scheduled(
            fixedDelayString = "${runtime.scheduler.run-schedules.dispatch-interval-ms:${runtime.schedule.dispatch-interval-ms:15000}}",
            initialDelayString = "${runtime.scheduler.run-schedules.dispatch-initial-delay-ms:${runtime.schedule.dispatch-initial-delay-ms:10000}}"
    )
    public void dispatchDueSchedules() {
        Instant now = clockPort.now();
        List<RunScheduleEntity> dueSchedules = scheduleRepository.findDueActive(now, PageRequest.of(0, 50));
        for (RunScheduleEntity schedule : dueSchedules) {
            dispatchSingleScheduleSafely(schedule, now);
        }
    }

    private void dispatchSingleScheduleSafely(RunScheduleEntity schedule, Instant now) {
        try {
            runScheduleService.dispatchDueSchedule(schedule.getId(), now);
        } catch (OptimisticLockingFailureException ex) {
            log.warn("schedule_lock_conflict schedule_id={}", schedule.getId());
        } catch (RuntimeException ex) {
            log.error("schedule_dispatch_failed schedule_id={}", schedule.getId(), ex);
        }
    }
}
