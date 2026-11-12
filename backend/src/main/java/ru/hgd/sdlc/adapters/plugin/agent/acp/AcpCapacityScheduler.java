package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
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
    private final RuntimeCommandService runtimeCommandService;
    private volatile boolean ready;

    public AcpCapacityScheduler(
            SettingsService settingsService,
            AcpProcessManager processManager,
            ExecutionRunRepository runRepository,
            RuntimeCommandService runtimeCommandService
    ) {
        this.settingsService = settingsService;
        this.processManager = processManager;
        this.runRepository = runRepository;
        this.runtimeCommandService = runtimeCommandService;
    }

    @EventListener
    void promoteOnReady(ApplicationReadyEvent ignored) {
        // Recovery and orphan process cleanup must finish before queued runs can start.
        ready = true;
        promote();
    }

    @Scheduled(fixedDelayString = "${runtime.queued-run-retry-ms:1000}",
            initialDelayString = "${runtime.queued-run-initial-delay-ms:1000}")
    void promoteOnTick() {
        if (ready) promote();
    }

    @EventListener
    void promoteOnSlotFreed(AcpSlotFreedEvent ignored) {
        if (ready) promote();
    }

    void promote() {
        // Gate continuations may lead to non-ACP nodes; ACP saturation must not block them.
        for (UUID runId : runRepository.findOldestQueuedRunIds("executor_capacity", 100)) {
            runtimeCommandService.tryDispatchQueuedRunStep(runId);
        }
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        if (maxLive <= 0) {
            return;
        }
        List<UUID> queuedRunIds = runRepository.findOldestQueuedRunIds("acp_capacity", maxLive);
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
            if (runtimeCommandService.tryDispatchQueuedRunStep(runId)) free--;
        }
    }

    private int freeCapacity(int maxLive) {
        return maxLive - processManager.liveCount();
    }

}
