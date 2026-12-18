package ru.hgd.sdlc.application.execution.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class RunScheduleDispatchJobLoggingTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void dispatchScheduledLogsFailureAndCountsIt(boolean lockConflict) {
        var repository = mock(ExecutionRunScheduleRepository.class);
        var service = mock(RunScheduleService.class);
        var calendar = mock(OwnedRunScheduleState.class);
        var invocation = mock(ScheduledJobHandler.Context.class);
        var wake = mock(ScheduledRunWake.class);
        Instant now = Instant.now();
        UUID failing = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        when(calendar.now()).thenReturn(now);
        when(calendar.dueIds(now, null, 50)).thenReturn(List.of(failing, next));
        when(invocation.ownsLease()).thenReturn(true);
        RuntimeException failure = lockConflict ? new OptimisticLockingFailureException("conflict")
                : new IllegalStateException("boom");
        when(service.dispatchScheduledDueSchedule(failing, invocation, wake)).thenThrow(failure);
        when(service.dispatchScheduledDueSchedule(next, invocation, wake)).thenReturn(RunScheduleService.CalendarOutcome.CREATED);
        var job = new RunScheduleDispatchJob(repository, service, mock(ClockPort.class));
        ReflectionTestUtils.setField(job, "ownedCalendar", calendar);
        var logger = (Logger) LoggerFactory.getLogger(RunScheduleDispatchJob.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertEquals(new SchedulerJobResult.Summary(2, 1, 0, 1), job.dispatchScheduled(invocation, wake).summary());
            verify(service).dispatchScheduledDueSchedule(next, invocation, wake);
            assertTrue(appender.list.stream().anyMatch(event -> event.getLevel() == Level.WARN
                    && event.getFormattedMessage().contains("schedule_dispatch_failed schedule_id=" + failing)
                    && event.getThrowableProxy() != null
                    && event.getThrowableProxy().getClassName().equals(failure.getClass().getName())
                    && event.getThrowableProxy().getMessage().equals(failure.getMessage())));
            verifyNoInteractions(repository);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
