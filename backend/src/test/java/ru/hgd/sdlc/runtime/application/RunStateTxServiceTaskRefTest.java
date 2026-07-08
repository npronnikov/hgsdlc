package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunStateTxServiceTaskRefTest {

    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);

    private RunStateTxService newService() {
        return new RunStateTxService(
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionGateInstanceRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(JsonPayloads.class),
                Mockito.mock(ClockPort.class),
                Mockito.mock(RunWorkspacePaths.class),
                Mockito.mock(AgentWorkspaceQuarantineService.class),
                Mockito.mock(HookDispatchService.class)
        );
    }

    @Test
    void recordsTaskRefWhenAbsent() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordTaskRef(runId, "  PROCREDIT-1234  ");

        assertEquals("PROCREDIT-1234", run.getTaskRef());
        verify(runRepository, times(1)).save(run);
    }

    @Test
    void firstNonEmptyTaskRefWins() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordTaskRef(runId, "PROCREDIT-1");
        service.recordTaskRef(runId, "OTHER-2");

        assertEquals("PROCREDIT-1", run.getTaskRef());
        verify(runRepository, times(1)).save(run);
    }

    @Test
    void doesNotOverwriteExistingTaskRef() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).taskRef("original-ref").build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordTaskRef(runId, "new-ref");

        assertEquals("original-ref", run.getTaskRef());
        verify(runRepository, never()).save(any());
    }

    @Test
    void truncatesTaskRefLongerThanColumnLimit() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        String longTaskRef = "A".repeat(100);
        service.recordTaskRef(runId, longTaskRef);

        assertEquals(64, run.getTaskRef().length());
        assertEquals(longTaskRef.substring(0, 64), run.getTaskRef());
        verify(runRepository, times(1)).save(run);
    }

    @Test
    void ignoresBlankOrNullTaskRef() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();

        service.recordTaskRef(runId, "   ");
        service.recordTaskRef(runId, null);

        // Blank/null must short-circuit before any repository lookup or write.
        verify(runRepository, never()).findById(eq(runId));
        verify(runRepository, never()).save(any());
    }
}
