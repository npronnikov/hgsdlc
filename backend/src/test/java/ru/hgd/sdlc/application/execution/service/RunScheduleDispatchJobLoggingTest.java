package ru.hgd.sdlc.application.execution.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RunScheduleDispatchJobLoggingTest {

    @Test
    void dispatchDueSchedulesLogsWarnOnLockConflict() {
        ExecutionRunScheduleRepository repository = mock(ExecutionRunScheduleRepository.class);
        RunScheduleService service = mock(RunScheduleService.class);
        ClockPort clock = mock(ClockPort.class);
        Instant now = Instant.now();
        RunScheduleEntity schedule = RunScheduleEntity.builder().id(UUID.randomUUID()).build();
        when(clock.now()).thenReturn(now);
        when(repository.findDispatchCandidates(eq(now), org.mockito.ArgumentMatchers.isNull(), any(PageRequest.class))).thenReturn(List.of(schedule));
        doThrow(new OptimisticLockingFailureException("conflict")).when(service).dispatchDueSchedule(schedule.getId(), now);
        RunScheduleDispatchJob job = new RunScheduleDispatchJob(repository, service, clock);
        ListAppender<ILoggingEvent> appender = attachAppender(RunScheduleDispatchJob.class);

        job.dispatchDueSchedules();

        assertTrue(appender.list.stream().anyMatch(event ->
                event.getLevel() == Level.WARN
                        && event.getFormattedMessage().contains("schedule_lock_conflict schedule_id=" + schedule.getId())
        ));
    }

    @Test
    void dispatchDueSchedulesLogsErrorOnRuntimeFailure() {
        ExecutionRunScheduleRepository repository = mock(ExecutionRunScheduleRepository.class);
        RunScheduleService service = mock(RunScheduleService.class);
        ClockPort clock = mock(ClockPort.class);
        Instant now = Instant.now();
        RunScheduleEntity schedule = RunScheduleEntity.builder().id(UUID.randomUUID()).build();
        when(clock.now()).thenReturn(now);
        when(repository.findDispatchCandidates(eq(now), org.mockito.ArgumentMatchers.isNull(), any(PageRequest.class))).thenReturn(List.of(schedule));
        doThrow(new RuntimeException("boom")).when(service).dispatchDueSchedule(schedule.getId(), now);
        RunScheduleDispatchJob job = new RunScheduleDispatchJob(repository, service, clock);
        ListAppender<ILoggingEvent> appender = attachAppender(RunScheduleDispatchJob.class);

        job.dispatchDueSchedules();

        assertTrue(appender.list.stream().anyMatch(event ->
                event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains("schedule_dispatch_failed schedule_id=" + schedule.getId())
                        && event.getThrowableProxy() != null
        ));
    }

    private ListAppender<ILoggingEvent> attachAppender(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }
}
