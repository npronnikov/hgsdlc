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

class RunStateTxServiceBranchPrefixTest {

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
    void recordsBranchPrefixWhenAbsent() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordBranchPrefix(runId, "  feature  ");

        assertEquals("feature", run.getBranchPrefix());
        verify(runRepository, times(1)).save(run);
    }

    @Test
    void doesNotOverwriteExistingBranchPrefix() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).branchPrefix("feature").build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordBranchPrefix(runId, "bugfix");

        assertEquals("feature", run.getBranchPrefix());
        verify(runRepository, never()).save(any());
    }

    @Test
    void truncatesBranchPrefixLongerThanColumnLimit() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        String longBranchPrefix = "b".repeat(100);
        service.recordBranchPrefix(runId, longBranchPrefix);

        assertEquals(64, run.getBranchPrefix().length());
        assertEquals(longBranchPrefix.substring(0, 64), run.getBranchPrefix());
        verify(runRepository, times(1)).save(run);
    }

    @Test
    void ignoresBlankOrNullBranchPrefix() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();

        service.recordBranchPrefix(runId, "   ");
        service.recordBranchPrefix(runId, null);

        // Blank/null must short-circuit before any repository lookup or write.
        verify(runRepository, never()).findById(eq(runId));
        verify(runRepository, never()).save(any());
    }
}
