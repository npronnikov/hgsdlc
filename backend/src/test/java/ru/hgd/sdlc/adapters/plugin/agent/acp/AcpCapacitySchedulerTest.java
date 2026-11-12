package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;

class AcpCapacitySchedulerTest {
    private final SettingsService settings = mock(SettingsService.class);
    private final AcpProcessManager processes = mock(AcpProcessManager.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final RuntimeCommandService runtime = mock(RuntimeCommandService.class);
    private final AcpCapacityScheduler scheduler = new AcpCapacityScheduler(settings, processes, runs, runtime);

    @Test
    void checksAdmissionForEachRunInsteadOfAssumingGlobalCapacityIsEnough() {
        UUID oldest = UUID.randomUUID(), next = UUID.randomUUID(), third = UUID.randomUUID();
        when(settings.getAcpMaxLiveProcesses()).thenReturn(3);
        when(processes.liveCount()).thenReturn(1);
        when(runs.findOldestQueuedRunIds("acp_capacity", 3)).thenReturn(List.of(oldest, next, third));
        when(runtime.tryDispatchQueuedRunStep(any())).thenReturn(true);
        when(processes.hasCapacity(oldest)).thenReturn(true);
        when(processes.hasCapacity(next)).thenReturn(true);

        scheduler.promote();

        verify(runtime).tryDispatchQueuedRunStep(oldest);
        verify(runtime).tryDispatchQueuedRunStep(next);
        verify(runtime, never()).tryDispatchQueuedRunStep(third);
    }

    @Test
    void usesLruCapacityCheckWhenLiveCountIsFull() {
        UUID queued = UUID.randomUUID();
        when(settings.getAcpMaxLiveProcesses()).thenReturn(1);
        when(processes.liveCount()).thenReturn(1, 0);
        when(processes.hasCapacity(queued)).thenReturn(true);
        when(runs.findOldestQueuedRunIds("acp_capacity", 1)).thenReturn(List.of(queued));

        scheduler.promote();

        verify(processes).hasCapacity(queued);
        verify(runtime).tryDispatchQueuedRunStep(queued);
    }

    @Test
    void rejectedSubmissionCanRetryOnNextTick() {
        UUID queued = UUID.randomUUID();
        when(runs.findOldestQueuedRunIds("executor_capacity", 100)).thenReturn(List.of(queued));
        when(runtime.tryDispatchQueuedRunStep(queued)).thenReturn(false, true);

        scheduler.promoteOnReady(null);
        scheduler.promoteOnTick();

        verify(runtime, times(2)).tryDispatchQueuedRunStep(queued);
    }

    @Test
    void gateContinuationIsNotBlockedByExhaustedAcpCapacity() {
        UUID gateRun = UUID.randomUUID(), acpRun = UUID.randomUUID();
        when(settings.getAcpMaxLiveProcesses()).thenReturn(1);
        when(processes.liveCount()).thenReturn(1);
        when(runs.findOldestQueuedRunIds("executor_capacity", 100)).thenReturn(List.of(gateRun));
        when(runs.findOldestQueuedRunIds("acp_capacity", 1)).thenReturn(List.of(acpRun));

        scheduler.promote();

        verify(runtime).tryDispatchQueuedRunStep(gateRun);
        verify(runtime, never()).tryDispatchQueuedRunStep(acpRun);
    }

    @Test
    void dispatchStartsOnlyAfterStartupRecovery() {
        UUID queued = UUID.randomUUID();
        when(runs.findOldestQueuedRunIds("executor_capacity", 100)).thenReturn(List.of(queued));

        scheduler.promoteOnTick();
        scheduler.promoteOnSlotFreed(null);
        verifyNoInteractions(runtime);
        scheduler.promoteOnReady(null);
        verify(runtime).tryDispatchQueuedRunStep(queued);
    }

    @Test
    void alreadySubmittedRunDoesNotConsumeAnotherCapacitySlot() {
        UUID submitted = UUID.randomUUID(), next = UUID.randomUUID();
        when(settings.getAcpMaxLiveProcesses()).thenReturn(2);
        when(processes.liveCount()).thenReturn(1);
        when(runs.findOldestQueuedRunIds("acp_capacity", 2)).thenReturn(List.of(submitted, next));
        when(processes.hasCapacity(submitted)).thenReturn(true);
        when(processes.hasCapacity(next)).thenReturn(true);
        when(runtime.tryDispatchQueuedRunStep(submitted)).thenReturn(false);

        scheduler.promote();

        verify(runtime).tryDispatchQueuedRunStep(next);
    }
    @Test
    void saturatedBenchmarkDoesNotBlockAnOrdinaryRunLaterInTheBatch() {
        UUID benchmark = UUID.randomUUID(), ordinary = UUID.randomUUID();
        when(settings.getAcpMaxLiveProcesses()).thenReturn(4);
        when(runs.findOldestQueuedRunIds("acp_capacity", 4)).thenReturn(List.of(benchmark, ordinary));
        when(processes.hasCapacity(benchmark)).thenReturn(false);
        when(processes.hasCapacity(ordinary)).thenReturn(true);
        scheduler.promote();
        verify(runtime, never()).tryDispatchQueuedRunStep(benchmark);
        verify(runtime).tryDispatchQueuedRunStep(ordinary);
    }

}
