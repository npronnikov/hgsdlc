package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.util.List;
import java.util.UUID;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Component
public class AcpCapacityScheduler {
    private final SettingsService settingsService;
    private final AcpProcessLifecyclePort processManager;
    private final ExecutionRunRepository runRepository;
    private final RuntimeCommandService runtimeCommandService;
    private volatile boolean ready;

    public AcpCapacityScheduler(
            SettingsService settingsService,
            AcpProcessLifecyclePort processManager,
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
        // The periodic retry dispatches outside the releasing process monitor.
    }

    void promote() {
        // Gate continuations may lead to non-ACP nodes; ACP saturation must not block them.
        for (UUID runId : runRepository.findOldestQueuedRunIds("executor_capacity", 100)) {
            runtimeCommandService.onWorkerWake(runId);
        }
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        if (maxLive <= 0) {
            return;
        }
        for (UUID runId : runRepository.findOldestQueuedRunIds(AiClarificationGateService.QUEUE_REASON, 100)) {
            if (processManager.hasCapacity(runId)) runtimeCommandService.onWorkerWake(runId);
        }
        List<UUID> queuedRunIds = runRepository.findOldestQueuedRunIds("acp_capacity", maxLive);
        for (UUID runId : queuedRunIds) {
            // A benchmark at its sublimit must not block ordinary Runs later in the batch.
            if (processManager.hasCapacity(runId)) runtimeCommandService.onWorkerWake(runId);
        }
    }

}
