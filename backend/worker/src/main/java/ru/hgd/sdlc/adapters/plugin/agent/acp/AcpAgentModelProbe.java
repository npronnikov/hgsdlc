package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses.TaskCleanupException;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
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
        long deadline = System.nanoTime() + probeTimeout.toNanos();
        UUID slot = processManager.acquireTransientSlot();
        RunActivityRegistry.Permit writer;
        try {
            writer = launcher.enterWriter(slot);
        } catch (RuntimeException | Error failure) {
            processManager.releaseTransientSlot(slot);
            if (failure instanceof RuntimeException) {
                throw new AcpModelProbeException(AcpModelProbeException.Reason.ACP_START_FAILED);
            }
            throw failure;
        }
        try (writer) {
            return probeAdmitted(codingAgent, slot, deadline);
        }
    }

    private List<AcpModelInfo> probeAdmitted(String codingAgent, UUID slot, long deadline) {
        Path workspace = null;
        AcpProcessLauncher.StartedAcpProcess started = null;
        try (var task = launcher.beginTask()) {
            try {
                workspace = Files.createTempDirectory(temporaryRoot, "hgsdlc-model-probe-");
                if (workspaceBootstrap != null) {
                    workspaceBootstrap.materializeAgentProjectSettings(codingAgent, workspace);
                }
                String agent = TextUtil.normalize(codingAgent);
                var environment = launcher.modelProbeEnvironment(agent, workspace);
                var catalog = launcher.discover(agent);
                if (System.nanoTime() >= deadline) {
                    throw new AcpRuntimeException("ACP_TIMEOUT", "Agent discovery timed out");
                }
                started = catalog == null
                        ? launcher.startTransient(codingAgent, workspace, slot, environment, remaining(deadline))
                        : launcher.startProbe(agent, workspace, slot, environment, remaining(deadline), catalog);
                AcpClientSideConnection.SessionResult session = started.connection()
                        .newSession(workspace, remaining(deadline));
                List<AcpClientSideConnection.ModelInfo> models = session.models() == null
                        || session.models().availableModels() == null
                        ? List.of()
                        : session.models().availableModels();
                var selected = models.stream()
                        .filter(java.util.Objects::nonNull)
                        .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description()))
                        .toList();
                if (catalog != null) {
                    if (selected.isEmpty()) throw new AcpModelProbeException(AcpModelProbeException.Reason.ACP_SESSION_FAILED);
                    launcher.publish(agent, catalog);
                }
                return selected;
            } catch (AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                started = pending.started();
                throw pending;
            } finally {
                if (started != null) {
                    var process = started;
                    if (task != null) {
                        launcher.afterTaskExit(process.process(), () -> launcher.stop(process));
                    } else {
                        stopUnmanagedProbe(process, codingAgent, workspace);
                    }
                }
            }
        } catch (Exception ex) {
            if (ex instanceof TaskCleanupException || launcher.hasUnconfirmedProcesses(slot)) {
                throw new IllegalStateException("ACP model probe cleanup is pending", ex);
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
            var reason = started == null || ex instanceof AcpProcessLauncher.ManagedStopUnconfirmed
                    ? AcpModelProbeException.Reason.ACP_START_FAILED
                    : AcpModelProbeException.Reason.ACP_SESSION_FAILED;
            throw new AcpModelProbeException(reason);
        } finally {
            // Task.close also confirms tickets for failed launches that returned no Process.
            if (launcher.hasUnconfirmedProcesses(slot)) {
                Path pendingWorkspace = workspace;
                launcher.deferProbeCleanup(slot, started, () -> cleanProbe(codingAgent, pendingWorkspace, slot));
            } else {
                cleanProbe(codingAgent, workspace, slot);
            }
        }
    }

    private void stopUnmanagedProbe(AcpProcessLauncher.StartedAcpProcess started, String codingAgent, Path workspace) {
        try {
            launcher.stop(started);
        } catch (RuntimeException failure) {
            log.warn("ACP model probe process cleanup failed coding_agent={} workspace={}", codingAgent, workspace,
                    failure);
        }
    }

    private void cleanProbe(String codingAgent, Path workspace, UUID slot) {
        try {
            if (workspace != null) {
                boolean deleted = FileSystemUtils.deleteRecursively(workspace);
                if (!deleted && Files.exists(workspace)) {
                    log.warn("ACP model probe workspace cleanup failed coding_agent={} workspace={}", codingAgent,
                            workspace);
                }
            }
        } catch (IOException | RuntimeException failure) {
            log.warn("ACP model probe workspace cleanup failed coding_agent={} workspace={}", codingAgent,
                    workspace, failure);
        } finally {
            processManager.releaseTransientSlot(slot);
        }
    }

    private Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1L, deadline - System.nanoTime()));
    }
}
