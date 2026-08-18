package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
@Profile("!e2e & !test")
public class AcpCodingAgentModelCatalogAdapter implements CodingAgentModelCatalogPort {
    private static final Logger log = LoggerFactory.getLogger(AcpCodingAgentModelCatalogAdapter.class);
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(30);

    private final AcpProcessLauncher launcher;
    private final AcpProcessManager processManager;
    private final Path temporaryRoot;
    private final Duration probeTimeout;

    @Autowired
    public AcpCodingAgentModelCatalogAdapter(AcpProcessLauncher launcher, AcpProcessManager processManager) {
        this(launcher, processManager, Path.of(System.getProperty("java.io.tmpdir")));
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot
    ) {
        this(launcher, processManager, temporaryRoot, PROBE_TIMEOUT);
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout
    ) {
        this.launcher = launcher;
        this.processManager = processManager;
        this.temporaryRoot = temporaryRoot;
        this.probeTimeout = probeTimeout;
    }

    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        Path workspace = null;
        AcpProcessLauncher.StartedAcpProcess started = null;
        boolean slotAcquired = false;
        long deadline = System.nanoTime() + probeTimeout.toNanos();
        try {
            workspace = Files.createTempDirectory(temporaryRoot, "hgsdlc-model-probe-");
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

    private Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1L, deadline - System.nanoTime()));
    }
}
