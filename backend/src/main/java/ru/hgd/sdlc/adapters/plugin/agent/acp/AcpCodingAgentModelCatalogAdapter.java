package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
@Profile("!e2e & !test")
public class AcpCodingAgentModelCatalogAdapter implements CodingAgentModelCatalogPort {
    private final AcpProcessLauncher launcher;
    private final AcpProcessManager processManager;
    private final Path temporaryRoot;

    @Autowired
    public AcpCodingAgentModelCatalogAdapter(AcpProcessLauncher launcher, AcpProcessManager processManager) {
        this(launcher, processManager, Path.of(System.getProperty("java.io.tmpdir")));
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot
    ) {
        this.launcher = launcher;
        this.processManager = processManager;
        this.temporaryRoot = temporaryRoot;
    }

    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        Path workspace = null;
        AcpProcessLauncher.StartedAcpProcess started = null;
        boolean slotAcquired = false;
        try {
            workspace = Files.createTempDirectory(temporaryRoot, "hgsdlc-model-probe-");
            processManager.acquireTransientSlot();
            slotAcquired = true;
            started = launcher.start(codingAgent, workspace, UUID.randomUUID(), List.of(), Map.of());
            return started.connection().newSession(workspace).models().availableModels().stream()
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
            } catch (RuntimeException ignored) {
            } finally {
                if (slotAcquired) {
                    processManager.releaseTransientSlot();
                }
                if (workspace != null) {
                    try {
                        FileSystemUtils.deleteRecursively(workspace);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }
}
