package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

@Component
@Profile("!e2e & !test")
public class AcpCodingAgentModelCatalogAdapter implements CodingAgentModelCatalogPort {
    private static final Logger log = LoggerFactory.getLogger(AcpCodingAgentModelCatalogAdapter.class);
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(30);

    private final AcpProcessLauncher launcher;
    private final AcpProcessManager processManager;
    private final Path temporaryRoot;
    private final Duration probeTimeout;
    private final RunWorkspaceBootstrap workspaceBootstrap;
    private final ConcurrentHashMap<String, CompletableFuture<List<AcpModelInfo>>> inFlightProbes =
            new ConcurrentHashMap<>();

    @Autowired
    public AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            RunWorkspaceBootstrap workspaceBootstrap
    ) {
        this(
                launcher,
                processManager,
                Path.of(System.getProperty("java.io.tmpdir")),
                PROBE_TIMEOUT,
                workspaceBootstrap
        );
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot
    ) {
        this(launcher, processManager, temporaryRoot, PROBE_TIMEOUT, null);
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout
    ) {
        this(launcher, processManager, temporaryRoot, probeTimeout, null);
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout,
            RunWorkspaceBootstrap workspaceBootstrap
    ) {
        this.launcher = launcher;
        this.processManager = processManager;
        this.temporaryRoot = temporaryRoot;
        this.probeTimeout = probeTimeout;
        this.workspaceBootstrap = workspaceBootstrap;
    }

    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        String probeKey = TextUtil.normalize(codingAgent);
        CompletableFuture<List<AcpModelInfo>> ownedProbe = new CompletableFuture<>();
        CompletableFuture<List<AcpModelInfo>> existingProbe = inFlightProbes.putIfAbsent(probeKey, ownedProbe);
        if (existingProbe != null) {
            return awaitProbe(existingProbe);
        }
        try {
            List<AcpModelInfo> models = probeModels(codingAgent);
            ownedProbe.complete(models);
            return models;
        } catch (RuntimeException | Error ex) {
            ownedProbe.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlightProbes.remove(probeKey, ownedProbe);
        }
    }

    private List<AcpModelInfo> probeModels(String codingAgent) {
        Path workspace = null;
        AcpProcessLauncher.StartedAcpProcess started = null;
        boolean slotAcquired = false;
        long deadline = System.nanoTime() + probeTimeout.toNanos();
        try {
            workspace = Files.createTempDirectory(temporaryRoot, "hgsdlc-model-probe-");
            if (workspaceBootstrap != null) {
                workspaceBootstrap.materializeAgentSettingsJson(codingAgent, workspace);
            }
            processManager.acquireTransientSlot();
            slotAcquired = true;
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
            if (ex instanceof AcpProcessLimitReachedException limitReached) {
                throw limitReached;
            }
            if (ex instanceof RunModelException runModelException) {
                throw runModelException;
            }
            throw RunModelException.catalogUnavailable();
        } finally {
            try {
                if (started != null) {
                    launcher.stop(started);
                }
            } catch (RuntimeException ex) {
                log.warn(
                        "ACP model probe process cleanup failed coding_agent={} workspace={}",
                        codingAgent,
                        workspace,
                        ex
                );
            } finally {
                if (slotAcquired) {
                    processManager.releaseTransientSlot();
                }
                if (workspace != null) {
                    try {
                        boolean deleted = FileSystemUtils.deleteRecursively(workspace);
                        if (!deleted && Files.exists(workspace)) {
                            log.warn(
                                    "ACP model probe workspace cleanup failed coding_agent={} workspace={}",
                                    codingAgent,
                                    workspace
                            );
                        }
                    } catch (IOException | RuntimeException ex) {
                        log.warn(
                                "ACP model probe workspace cleanup failed coding_agent={} workspace={}",
                                codingAgent,
                                workspace,
                                ex
                        );
                    }
                }
            }
        }
    }

    private List<AcpModelInfo> awaitProbe(CompletableFuture<List<AcpModelInfo>> probe) {
        try {
            return probe.join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw ex;
        }
    }

    private Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1L, deadline - System.nanoTime()));
    }
}
