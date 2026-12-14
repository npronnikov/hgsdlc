package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AcpAgentModelProbe implements AcpModelCatalogProbe {
    private static final Logger log = LoggerFactory.getLogger(AcpAgentModelProbe.class);

    private final AcpProcessLauncher launcher;
    private final AcpProcessManager processManager;
    private final Path temporaryRoot;
    private final Duration probeTimeout;
    private final RunWorkspaceBootstrap workspaceBootstrap;

    public AcpAgentModelProbe(AcpProcessLauncher launcher, AcpProcessManager processManager,
            RunWorkspaceBootstrap workspaceBootstrap) {
        this(launcher, processManager, Path.of(System.getProperty("java.io.tmpdir")), Duration.ofSeconds(30),
                workspaceBootstrap);
    }

    AcpAgentModelProbe(AcpProcessLauncher launcher, AcpProcessManager processManager, Path temporaryRoot,
            Duration probeTimeout, RunWorkspaceBootstrap workspaceBootstrap) {
        this.launcher = launcher;
        this.processManager = processManager;
        this.temporaryRoot = temporaryRoot;
        this.probeTimeout = probeTimeout;
        this.workspaceBootstrap = workspaceBootstrap;
    }

    @Override
    public List<AcpModelInfo> probeModels(String codingAgent) {
        Path workspace = null;
        AcpProcessLauncher.StartedAcpProcess started = null;
        UUID slot = null;
        boolean cleanupDeferred = false;
        long deadline = System.nanoTime() + probeTimeout.toNanos();
        try {
            workspace = Files.createTempDirectory(temporaryRoot, "hgsdlc-model-probe-");
            if (workspaceBootstrap != null) {
                workspaceBootstrap.materializeAgentSettingsJson(codingAgent, workspace);
            }
            slot = processManager.acquireTransientSlot();
            started = launcher.start(
                    codingAgent,
                    workspace,
                    UUID.randomUUID(),
                    List.of(),
                    Map.of(),
                    remaining(deadline)
            );
            AcpClientSideConnection.SessionResult session = started.connection()
                    .newSession(workspace, remaining(deadline));
            List<AcpClientSideConnection.ModelInfo> models = session.models() == null
                    || session.models().availableModels() == null
                    ? List.of()
                    : session.models().availableModels();
            return models.stream()
                    .filter(java.util.Objects::nonNull)
                    .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description()))
                    .toList();
        } catch (Exception ex) {
            if (ex instanceof AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                deferProbeCleanup(pending.started(), codingAgent, workspace, slot);
                cleanupDeferred = true;
            }
            if (ex instanceof AcpProcessLimitReachedException limitReached) {
                throw limitReached;
            }
            if (ex instanceof AcpRuntimeException error && "ACP_TIMEOUT".equals(error.getErrorCode())) {
                throw new AcpModelProbeException(AcpModelProbeException.Reason.ACP_TIMEOUT);
            }
            if (ex instanceof AcpProcessLauncher.InitializationFailure) {
                throw new AcpModelProbeException(AcpModelProbeException.Reason.ACP_INITIALIZE_FAILED);
            }
            var reason = started == null ? AcpModelProbeException.Reason.ACP_START_FAILED
                    : AcpModelProbeException.Reason.ACP_SESSION_FAILED;
            throw new AcpModelProbeException(reason);
        } finally {
            if (!cleanupDeferred && !stopAndCleanProbe(started, codingAgent, workspace, slot)) {
                throw new IllegalStateException("ACP model probe cleanup is pending");
            }
        }
    }

    private boolean stopAndCleanProbe(AcpProcessLauncher.StartedAcpProcess started, String codingAgent,
            Path workspace, UUID slot) {
        try {
            if (started != null) {
                launcher.stop(started);
            }
        } catch (RuntimeException failure) {
            log.warn("ACP model probe process cleanup failed coding_agent={} workspace={}", codingAgent, workspace,
                    failure);
            if (launcher.hasManagedGroup(started.process())) {
                deferProbeCleanup(started, codingAgent, workspace, slot);
                return false;
            }
        }
        cleanProbe(codingAgent, workspace, slot);
        return true;
    }

    private void deferProbeCleanup(AcpProcessLauncher.StartedAcpProcess started, String codingAgent, Path workspace,
            UUID slot) {
        launcher.deferCleanup(started, () -> cleanProbe(codingAgent, workspace, slot));
    }

    private void cleanProbe(String codingAgent, Path workspace, UUID slot) {
        if (slot != null) {
            processManager.releaseTransientSlot(slot);
        }
        if (workspace == null) {
            return;
        }
        try {
            boolean deleted = FileSystemUtils.deleteRecursively(workspace);
            if (!deleted && Files.exists(workspace)) {
                log.warn("ACP model probe workspace cleanup failed coding_agent={} workspace={}", codingAgent,
                        workspace);
            }
        } catch (IOException | RuntimeException failure) {
            log.warn("ACP model probe workspace cleanup failed coding_agent={} workspace={}", codingAgent,
                    workspace, failure);
        }
    }

    private Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1L, deadline - System.nanoTime()));
    }
}
