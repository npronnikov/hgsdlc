package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AcpDeferredCleanupTest {
    @Test
    void retriesPendingJudgeReleasesEvenWhenLauncherCleanupFails() {
        var launcher = mock(AcpProcessLauncher.class);
        var manager = mock(AcpProcessManager.class);
        doThrow(new IllegalStateException("cleanup failed")).when(launcher).retryDeferredCleanup();

        new AcpDeferredCleanup(launcher, manager).retry();

        verify(launcher).retryDeferredCleanup();
        verify(manager).retryPendingBenchmarkReleases();
    }
}
