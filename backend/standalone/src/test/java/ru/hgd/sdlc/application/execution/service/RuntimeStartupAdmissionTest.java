package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.shared.ConflictException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeStartupAdmissionTest {
    @Test void scheduleTickCannotConsumeWorkBeforeStartupRecoveryCompletes() {
        var admission = new RuntimeStartupAdmission();
        var repository = mock(ExecutionRunScheduleRepository.class);
        var job = new RunScheduleDispatchJob(repository, mock(RunScheduleService.class), mock(ClockPort.class));
        ReflectionTestUtils.setField(job, "startupAdmission", admission);
        job.dispatchDueSchedules();
        verifyNoInteractions(repository);
        assertThrows(ConflictException.class, admission::requireReady);
        admission.applicationReady();
        assertDoesNotThrow(admission::requireReady);
        job.dispatchDueSchedules();
        verify(repository).findDispatchCandidates(any(), isNull(), any());
    }
}
