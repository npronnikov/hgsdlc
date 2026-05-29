package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

class RunWorkspaceBootstrapTest {

    @TempDir
    Path tempDir;

    @Test
    void materializesCodexSettingsJsonWhenEnabled() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.isRuntimeAgentSettingsJsonEnabled("codex")).thenReturn(true);
        Mockito.when(settingsService.getRuntimeAgentSettingsJson("codex")).thenReturn("{\n  \"env\": {}\n}\n");

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);

        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                Mockito.mock(WorkBranchService.class),
                settingsService,
                workspaceFs,
                workspacePort,
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(RunStateTxService.class),
                Mockito.mock(AuditTxService.class),
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                runWorkspacePaths,
                Mockito.mock(AgentWorkspaceQuarantineService.class)
        );

        Path runWorkspaceRoot = tempDir.resolve("run-codex");
        Files.createDirectories(runWorkspaceRoot.resolve(".git"));

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(runWorkspaceRoot.toString())
                .flowSnapshotJson("{\"coding_agent\":\"codex\"}")
                .featureRequest("Implement codex support")
                .contextFileManifestJson("[]")
                .build();

        bootstrap.ensureWorkspacePrepared(run);

        Path settingsPath = runWorkspaceRoot.resolve(".codex").resolve("settings.json");
        Assertions.assertTrue(Files.exists(settingsPath));
        Assertions.assertEquals("{\n  \"env\": {}\n}\n", Files.readString(settingsPath, StandardCharsets.UTF_8));
    }
}
