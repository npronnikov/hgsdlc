package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Optional;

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
    void sweepStaleProcesses() {
        Instant cutoff = Instant.now().minusSeconds(settingsService.getAcpGateIdleTimeoutSeconds());
        // wf_68069663 #3: iterate the FULL tracked set, not liveProcesses() — the
        // alive-filtered view hides a dead entry of a gate-wait run, and stop() fires
        // only on terminal run transitions, so such an entry would leak forever.
        for (AcpRunProcess process : processManager.trackedProcesses()) {
            Optional<RunEntity> run = runRepository.findById(process.runId());
            if (run.isPresent() && run.get().getStatus().isTerminal()) {
                stopTerminalRunProcess(process, run.get());
                continue;
            }
            if (!process.process().isAlive()) {
                collectDeadGateWaitProcess(process, run);
                continue;
            }
            if (process.status() != AcpProcessStatus.IDLE || !process.lastSeenAt().isBefore(cutoff)) {
                continue;
            }
            run.filter(current -> RunStatus.gateWaitStatuses().contains(current.getStatus()))
                    .ifPresent(current -> processManager.suspendIdle(current.getId()));
        }
    }

    // Insurance for terminal runs (COMPLETED/FAILED/CANCELLED/CRASHED): every terminal
    // transition path is supposed to stop() the process itself (node finish, failRun,
    // cancel, publish success and, since the publish-failure fix, markPublishFailed), so
    // normally there is nothing to do here. But a missed path would leak a live IDLE
    // process that eats an acp_max_live_processes slot forever — terminal statuses never
    // turn active again (restarts create a new run), so re-checking the DB status right
    // before the stop cannot race a respawn. The status check follows the tracked entry,
    // not the whole runs table: synthetic owners absent from the DB (benchmark judge,
    // assistant sessions) are skipped, and the sweep cost stays bounded by the tracked
    // set instead of growing with run history.
    private void stopTerminalRunProcess(AcpRunProcess process, RunEntity run) {
        processManager.stop(run.getId(), "run reached terminal status");
    }

    // A dead process needs no idle timeout: once its run is confirmed parked in a human
    // gate, the entry is pure garbage (ensureRunProcess respawns a fresh process when
    // the gate resolves). Deliberately scoped to gate-wait runs: a dead entry of a
    // RUNNING run is owned by its EOF path — the run fails, transitions to terminal
    // and stop() collects the entry there.
    private void collectDeadGateWaitProcess(AcpRunProcess process, Optional<RunEntity> run) {
        run.filter(current -> RunStatus.gateWaitStatuses().contains(current.getStatus()))
                .ifPresent(current -> processManager.collectDeadGateWaitProcess(current.getId()));
    }
}
