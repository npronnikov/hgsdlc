package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;

class DebugContinuationCapacityDispatchTest {
    @Test
    void capacityPromotionKeepsEpochFromBeforeQueuedRunWasResumed() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).debugContinuationEpoch(0).build();
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAcpMaxLiveProcesses()).thenReturn(1);
        AcpProcessManager processes = mock(AcpProcessManager.class);
        when(processes.liveCount()).thenReturn(0);
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findOldestQueuedRunIds(1)).thenReturn(List.of(runId));
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        RunStateTxService state = mock(RunStateTxService.class);
        when(state.markRunResumed(runId)).thenAnswer(invocation -> {
            run.setDebugContinuationEpoch(1);
            return true;
        });
        RuntimeCommandService runtime = mock(RuntimeCommandService.class);
        AcpCapacityScheduler scheduler = new AcpCapacityScheduler(settings, processes, runs, state, runtime);
        scheduler.setEpochCoordination(new DebugWorkerEpochService(runs));

        scheduler.promote();

        verify(runtime).dispatchProcessRunStep(runId, 0);
        verify(runtime, never()).dispatchProcessRunStep(runId);
    }
}
