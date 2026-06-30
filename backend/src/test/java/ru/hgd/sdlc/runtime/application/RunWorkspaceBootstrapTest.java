package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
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
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class RunWorkspaceBootstrapTest {

    @TempDir
    Path tempDir;

    @Test
    void bootstrapDoesNotMaterializeCodexSettingsJsonBeforeAiNodeExecution() throws Exception {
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
        Assertions.assertFalse(Files.exists(settingsPath));
    }

    @Test
    void checkoutBootstrapDoesNotTransitionWorkspaceIntoAgentRuntimeView() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getRuntimeAgentRulesPolicy("qwen")).thenReturn("project_only");
        Mockito.when(settingsService.isRuntimeAgentSettingsJsonEnabled("qwen")).thenReturn(true);
        Mockito.when(settingsService.getRuntimeAgentSettingsJson("qwen")).thenReturn("{\"mode\":\"runtime\"}\n");

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);
        WorkBranchService workBranchService = Mockito.mock(WorkBranchService.class);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                workBranchService,
                settingsService,
                workspaceFs,
                workspacePort,
                projectRepository,
                runStateTxService,
                Mockito.mock(AuditTxService.class),
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                runWorkspacePaths,
                quarantineService
        );

        Path runWorkspaceRoot = tempDir.resolve("run-qwen");
        Files.createDirectories(runWorkspaceRoot);
        Mockito.when(workBranchService.runGitCheckout(Mockito.any(), Mockito.eq(runWorkspaceRoot)))
                .thenAnswer(invocation -> {
                    Files.createDirectories(runWorkspaceRoot.resolve(".git"));
                    return new ru.hgd.sdlc.application.execution.result.CommandResult(0, "", "", "stdout", "stderr");
                });
        Mockito.when(workBranchService.readGitHead(Mockito.any(), Mockito.eq(runWorkspaceRoot))).thenReturn("abc123");

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .workspaceRoot(runWorkspaceRoot.toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}")
                .targetBranch("main")
                .workBranch("codex/test")
                .featureRequest("Implement runtime quarantine")
                .contextFileManifestJson("[]")
                .build();
        Mockito.when(projectRepository.findById(run.getProjectId())).thenReturn(Optional.of(
                Project.builder()
                        .id(run.getProjectId())
                        .name("demo")
                        .repoUrl("https://example.com/repo.git")
                        .defaultBranch("main")
                        .status(ProjectStatus.ACTIVE)
                        .createdAt(Instant.parse("2026-06-25T12:00:00Z"))
                        .updatedAt(Instant.parse("2026-06-25T12:00:00Z"))
                        .build()
        ));

        bootstrap.ensureWorkspacePrepared(run);

        Mockito.verifyNoInteractions(quarantineService);
        Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(".qwen/settings.json")));
        // Run diff baseline is captured from HEAD right after checkout, before any node runs.
        Mockito.verify(runStateTxService).recordBaseHeadSha(run.getId(), "abc123");
    }
}
