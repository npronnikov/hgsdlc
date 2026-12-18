package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher.ManagedStopUnconfirmed;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher.StartedAcpProcess;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;

/** A transient slot and its workspace must outlive the entire managed process group. */
final class TransientAcpProcess implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TransientAcpProcess.class);
    private final AcpProcessLauncher launcher;
    private final AcpProcessManager manager;
    final Path workspace;
    private UUID slot;
    private StartedAcpProcess started;
    private boolean deferred;

    TransientAcpProcess(AcpProcessLauncher launcher, AcpProcessManager manager, Path parent, String prefix)
            throws IOException {
        this.launcher = launcher;
        this.manager = manager;
        workspace = Files.createTempDirectory(parent, prefix);
    }

    StartedAcpProcess start(Function<UUID, StartedAcpProcess> launch) {
        slot = manager.acquireTransientSlot();
        try {
            started = launch.apply(slot);
            return started;
        } catch (ManagedStopUnconfirmed pending) {
            defer(pending.started());
            throw pending;
        }
    }

    @Override
    public void close() {
        if (deferred) return;
        try {
            if (started != null) launcher.stop(started);
        } catch (RuntimeException failure) {
            if (failure instanceof ManagedStopUnconfirmed || launcher.hasManagedGroup(started.process())) {
                defer(started);
                throw failure;
            }
            log.warn("ACP process cleanup failed workspace={}", workspace);
        } finally {
            if (!deferred) release();
        }
    }

    private void defer(StartedAcpProcess process) {
        deferred = true;
        launcher.deferCleanup(process, this::release);
    }

    private void release() {
        if (slot != null) manager.releaseTransientSlot(slot);
        try {
            if (!FileSystemUtils.deleteRecursively(workspace) && Files.exists(workspace)) {
                log.warn("ACP workspace cleanup failed workspace={}", workspace);
            }
        } catch (IOException | RuntimeException failure) {
            log.warn("ACP workspace cleanup failed workspace={}", workspace, failure);
        }
    }
}
