package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;

@Component
public class AcpProcessSweeper {
    private final AcpProcessManager processManager;
    private final ExecutionRunRepository runRepository;
    private final SettingsService settingsService;

    public AcpProcessSweeper(
            AcpProcessManager processManager,
            ExecutionRunRepository runRepository,
            SettingsService settingsService
    ) {
        this.processManager = processManager;
        this.runRepository = runRepository;
        this.settingsService = settingsService;
    }

    @Scheduled(fixedDelay = 60_000L)
    void sweepIdleGateProcesses() {
        Instant cutoff = Instant.now().minusSeconds(settingsService.getAcpGateIdleTimeoutSeconds());
        for (AcpRunProcess process : processManager.liveProcesses()) {
            if (process.status() != AcpProcessStatus.IDLE || !process.lastSeenAt().isBefore(cutoff)) {
                continue;
            }
            runRepository.findById(process.runId())
                    .filter(run -> RunStatus.gateWaitStatuses().contains(run.getStatus()))
                    .ifPresent(run -> processManager.suspendIdle(run.getId()));
        }
    }
}
