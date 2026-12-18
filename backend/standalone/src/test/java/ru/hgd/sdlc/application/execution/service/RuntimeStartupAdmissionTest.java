package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeStartupAdmissionTest {
    @Test void scheduleTickCannotConsumeWorkBeforeStartupRecoveryCompletes() {
        var admission = new RuntimeStartupAdmission();
        var calendar = mock(OwnedRunScheduleState.class);
        var service = mock(RunScheduleService.class);
        var invocation = mock(ScheduledJobHandler.Context.class);
        var wake = mock(ScheduledRunWake.class);
        var job = new RunScheduleDispatchJob(service, calendar, admission);
        var now = Instant.now();
        when(calendar.now()).thenReturn(now);
        when(calendar.dueIds(now, null, 50)).thenReturn(List.of());

        assertEquals(SchedulerJobResult.deferred("RUNTIME_NOT_READY"), job.dispatchScheduled(invocation, wake));
        verifyNoInteractions(calendar, service, wake);
        assertThrows(ConflictException.class, admission::requireReady);
        admission.applicationReady();
        assertDoesNotThrow(admission::requireReady);
        assertEquals(SchedulerJobResult.succeeded(SchedulerJobResult.Summary.EMPTY), job.dispatchScheduled(invocation, wake));
        verify(calendar).dueIds(now, null, 50);
        verifyNoInteractions(service, wake);
    }
}
