package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.OptimisticLockingFailureException;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.util.List;
import java.util.UUID;

class AcpCapacitySchedulerTest {

    @Test
    void promoteResumesOldestQueuedRunsUpToFreeCapacity() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RuntimeCommandService runtimeCommandService = Mockito.mock(RuntimeCommandService.class);
        AcpCapacityScheduler scheduler = new AcpCapacityScheduler(
                settingsService,
                processManager,
                runRepository,
                runStateTxService,
                runtimeCommandService
        );
        UUID oldest = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        Mockito.when(settingsService.getAcpMaxLiveProcesses()).thenReturn(3);
        Mockito.when(processManager.liveCount()).thenReturn(1);
        Mockito.when(runRepository.findOldestQueuedRunIds(3)).thenReturn(List.of(oldest, next, third));
        Mockito.when(runStateTxService.markRunResumed(oldest)).thenReturn(true);
        Mockito.when(runStateTxService.markRunResumed(next)).thenReturn(true);

        scheduler.promote();

        Mockito.verify(runRepository).findOldestQueuedRunIds(3);
        Mockito.verify(runStateTxService).markRunResumed(oldest);
        Mockito.verify(runStateTxService).markRunResumed(next);
        Mockito.verify(runStateTxService, Mockito.never()).markRunResumed(third);
        Mockito.verify(runtimeCommandService).dispatchProcessRunStep(oldest);
        Mockito.verify(runtimeCommandService).dispatchProcessRunStep(next);
        Mockito.verify(runtimeCommandService, Mockito.never()).dispatchProcessRunStep(third);
    }

    @Test
    void promoteUsesLruCapacityCheckWhenLiveCountIsFull() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RuntimeCommandService runtimeCommandService = Mockito.mock(RuntimeCommandService.class);
        AcpCapacityScheduler scheduler = new AcpCapacityScheduler(
                settingsService,
                processManager,
                runRepository,
                runStateTxService,
                runtimeCommandService
        );
        UUID queued = UUID.randomUUID();
        Mockito.when(settingsService.getAcpMaxLiveProcesses()).thenReturn(1);
        Mockito.when(processManager.liveCount()).thenReturn(1, 0);
        Mockito.when(processManager.hasCapacity(queued)).thenReturn(true);
        Mockito.when(runRepository.findOldestQueuedRunIds(1)).thenReturn(List.of(queued));
        Mockito.when(runStateTxService.markRunResumed(queued)).thenReturn(true);

        scheduler.promote();

        Mockito.verify(processManager).hasCapacity(queued);
        Mockito.verify(runStateTxService).markRunResumed(queued);
        Mockito.verify(runtimeCommandService).dispatchProcessRunStep(queued);
    }

    @Test
    void promoteSkipsOptimisticResumeRaceAndContinuesWithNextQueuedRun() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RuntimeCommandService runtimeCommandService = Mockito.mock(RuntimeCommandService.class);
        AcpCapacityScheduler scheduler = new AcpCapacityScheduler(
                settingsService,
                processManager,
                runRepository,
                runStateTxService,
                runtimeCommandService
        );
        UUID raced = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        Mockito.when(settingsService.getAcpMaxLiveProcesses()).thenReturn(2);
        Mockito.when(processManager.liveCount()).thenReturn(0);
        Mockito.when(runRepository.findOldestQueuedRunIds(2)).thenReturn(List.of(raced, next));
        Mockito.when(runStateTxService.markRunResumed(raced))
                .thenThrow(new OptimisticLockingFailureException("resume race"));
        Mockito.when(runStateTxService.markRunResumed(next)).thenReturn(true);

        scheduler.promote();

        Mockito.verify(runtimeCommandService, Mockito.never()).dispatchProcessRunStep(raced);
        Mockito.verify(runtimeCommandService).dispatchProcessRunStep(next);
    }
}
