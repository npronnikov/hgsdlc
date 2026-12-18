package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RunScheduleDispatchJobTest {
    private static final Instant NOW = Instant.parse("2026-05-29T11:00:00Z");

    @Test
    void blockedFirstPageDoesNotStarveLaterCandidatesAndCursorSurvivesTickLimit() {
        var repository = mock(ExecutionRunScheduleRepository.class);
        var service = mock(RunScheduleService.class);
        var calendar = mock(OwnedRunScheduleState.class);
        var invocation = mock(ScheduledJobHandler.Context.class);
        var wake = mock(ScheduledRunWake.class);
        when(calendar.now()).thenReturn(NOW);
        when(invocation.ownsLease()).thenReturn(true);
        var job = new RunScheduleDispatchJob(repository, service, mock(ClockPort.class));
        ReflectionTestUtils.setField(job, "ownedCalendar", calendar);
        var candidates = IntStream.rangeClosed(1, 260).mapToObj(i -> new UUID(0, i)).toList();
        when(calendar.dueIds(eq(NOW), any(), eq(50))).thenAnswer(call -> {
            UUID cursor = call.getArgument(1);
            return candidates.stream().filter(id -> cursor == null || id.compareTo(cursor) > 0).limit(50).toList();
        });
        when(service.dispatchScheduledDueSchedule(any(), eq(invocation), eq(wake)))
                .thenReturn(RunScheduleService.CalendarOutcome.SKIPPED);
        // A failed candidate must advance the cursor just like a blocked one.
        when(service.dispatchScheduledDueSchedule(candidates.getFirst(), invocation, wake))
                .thenThrow(new IllegalStateException("one bad schedule"));

        assertEquals(new SchedulerJobResult.Summary(200, 0, 199, 1), job.dispatchScheduled(invocation, wake).summary());
        verify(service, times(200)).dispatchScheduledDueSchedule(any(), eq(invocation), eq(wake));
        assertEquals(new SchedulerJobResult.Summary(60, 0, 60, 0), job.dispatchScheduled(invocation, wake).summary());
        for (var candidate : candidates) {
            verify(service).dispatchScheduledDueSchedule(candidate, invocation, wake);
        }
        verify(service, times(260)).dispatchScheduledDueSchedule(any(), eq(invocation), eq(wake));
        // Simulate candidates disappearing after processing. A completed pass starts from the beginning.
        when(calendar.dueIds(eq(NOW), isNull(), eq(50))).thenReturn(List.of(candidates.get(5)));
        assertEquals(new SchedulerJobResult.Summary(1, 0, 1, 0), job.dispatchScheduled(invocation, wake).summary());
        verify(service, times(2)).dispatchScheduledDueSchedule(candidates.get(5), invocation, wake);
        verifyNoInteractions(repository);
    }
}
