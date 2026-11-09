package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.event.EventListener;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.util.List;
import java.util.UUID;

@Component
public class AcpCapacityScheduler {
    private final SettingsService settingsService;
    private final AcpProcessManager processManager;
    private final ExecutionRunRepository runRepository;
    private final RunStateTxService runStateTxService;
    private final RuntimeCommandService runtimeCommandService;
    private ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService workerEpochs;

    @org.springframework.beans.factory.annotation.Autowired
    void setEpochCoordination(ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService workerEpochs) {
        this.workerEpochs = workerEpochs;
    }

    public AcpCapacityScheduler(
            SettingsService settingsService,
            AcpProcessManager processManager,
            ExecutionRunRepository runRepository,
            RunStateTxService runStateTxService,
            RuntimeCommandService runtimeCommandService
    ) {
        this.settingsService = settingsService;
        this.processManager = processManager;
        this.runRepository = runRepository;
        this.runStateTxService = runStateTxService;
        this.runtimeCommandService = runtimeCommandService;
    }

    @Scheduled(fixedDelay = 10_000L)
    void promoteOnTick() {
        promote();
    }

    @EventListener
    void promoteOnSlotFreed(AcpSlotFreedEvent ignored) {
        promote();
    }

    void promote() {
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        if (maxLive <= 0) {
            return;
        }
        List<UUID> queuedRunIds = runRepository.findOldestQueuedRunIds(maxLive);
        int free = freeCapacity(maxLive);
        for (UUID runId : queuedRunIds) {
            if (free <= 0) {
                if (!processManager.hasCapacity(runId)) {
                    break;
                }
                free = freeCapacity(maxLive);
                if (free <= 0) {
                    break;
                }
            }
            long capturedEpoch;
            try {
                capturedEpoch = workerEpochs == null ? 0 : workerEpochs.currentEpoch(runId);
            } catch (ru.hgd.sdlc.domain.shared.NotFoundException ex) {
                continue;
            }
            if (!markRunResumed(runId)) {
                continue;
            }
            if (workerEpochs == null) runtimeCommandService.dispatchProcessRunStep(runId);
            else runtimeCommandService.dispatchProcessRunStep(runId, capturedEpoch);
            free--;
        }
    }

    private int freeCapacity(int maxLive) {
        return maxLive - processManager.liveCount();
    }

    private boolean markRunResumed(UUID runId) {
        try {
            return runStateTxService.markRunResumed(runId);
        } catch (OptimisticLockingFailureException ignored) {
            return false;
        }
    }
}
