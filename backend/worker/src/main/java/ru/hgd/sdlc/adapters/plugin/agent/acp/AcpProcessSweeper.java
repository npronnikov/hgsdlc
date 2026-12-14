package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Instant;
import java.util.function.IntSupplier;

public class AcpProcessSweeper {
    private static final Logger log = LoggerFactory.getLogger(AcpProcessSweeper.class);

    private final AcpProcessManager processManager;
    private final IntSupplier gateIdleTimeoutSeconds;

    public AcpProcessSweeper(AcpProcessManager processManager, IntSupplier gateIdleTimeoutSeconds) {
        this.processManager = processManager;
        this.gateIdleTimeoutSeconds = gateIdleTimeoutSeconds;
    }

    @Scheduled(fixedDelay = 60_000L)
    void sweepStaleProcesses() {
        Instant cutoff = Instant.now().minusSeconds(gateIdleTimeoutSeconds.getAsInt());
        // Include dead entries so they can be released while their Runs wait at a Gate.
        for (AcpRunProcess process : processManager.trackedProcesses()) {
            try {
                processManager.sweepProcess(process, cutoff);
            } catch (RuntimeException ex) {
                log.warn("ACP process sweep failed: run_id={}", process.runId(), ex);
            }
        }
    }
}
