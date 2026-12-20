package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class AcpDeferredCleanup {
    private static final Logger log = LoggerFactory.getLogger(AcpDeferredCleanup.class);

    private final AcpProcessLauncher launcher;
    private final AcpProcessManager manager;

    public AcpDeferredCleanup(AcpProcessLauncher launcher, AcpProcessManager manager) {
        this.launcher = launcher;
        this.manager = manager;
    }

    public void retry() {
        try {
            launcher.retryDeferredCleanup();
        } catch (RuntimeException failure) {
            log.warn("Deferred ACP process cleanup failed", failure);
        }
        manager.retryPendingBenchmarkReleases();
    }
}
