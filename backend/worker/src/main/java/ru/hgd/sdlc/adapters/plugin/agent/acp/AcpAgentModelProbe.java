package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AcpAgentModelProbe implements AcpModelCatalogProbe {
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
        AcpProcessLauncher.StartedAcpProcess started = null;
        long deadline = System.nanoTime() + probeTimeout.toNanos();
        try (var process = new TransientAcpProcess(launcher, processManager, temporaryRoot, "hgsdlc-model-probe-")) {
            if (workspaceBootstrap != null) {
                workspaceBootstrap.materializeAgentSettingsJson(codingAgent, process.workspace);
            }
            started = process.start(slot -> launcher.startTransient(codingAgent, process.workspace,
                    UUID.randomUUID(), List.of(), Map.of(), remaining(deadline)));
            var session = started.connection().newSession(process.workspace, remaining(deadline));
            List<AcpClientSideConnection.ModelInfo> models = session.models() == null
                    || session.models().availableModels() == null
                    ? List.of()
                    : session.models().availableModels();
            return models.stream()
                    .filter(java.util.Objects::nonNull)
                    .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description()))
                    .toList();
        } catch (Exception ex) {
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
        }
    }

    private Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1L, deadline - System.nanoTime()));
    }
}
