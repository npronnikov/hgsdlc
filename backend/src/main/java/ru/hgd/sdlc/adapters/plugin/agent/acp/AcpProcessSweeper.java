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
        // wf_68069663 #3: iterate the FULL tracked set, not liveProcesses() — the
        // alive-filtered view hides a dead entry of a gate-wait run, and stop() fires
        // only on terminal run transitions, so such an entry would leak forever.
        for (AcpRunProcess process : processManager.trackedProcesses()) {
            if (!process.process().isAlive()) {
                collectDeadGateWaitProcess(process);
                continue;
            }
            if (process.status() != AcpProcessStatus.IDLE || !process.lastSeenAt().isBefore(cutoff)) {
                continue;
            }
            runRepository.findById(process.runId())
                    .filter(run -> RunStatus.gateWaitStatuses().contains(run.getStatus()))
                    .ifPresent(run -> processManager.suspendIdle(run.getId()));
        }
    }

    // A dead process needs no idle timeout: once its run is confirmed parked in a human
    // gate, the entry is pure garbage (ensureRunProcess respawns a fresh process when
    // the gate resolves). Deliberately scoped to gate-wait runs: a dead entry of a
    // RUNNING run is owned by its EOF path — the run fails, transitions to terminal
    // and stop() collects the entry there.
    private void collectDeadGateWaitProcess(AcpRunProcess process) {
        runRepository.findById(process.runId())
                .filter(run -> RunStatus.gateWaitStatuses().contains(run.getStatus()))
                .ifPresent(run -> processManager.collectDeadGateWaitProcess(run.getId()));
    }
}
