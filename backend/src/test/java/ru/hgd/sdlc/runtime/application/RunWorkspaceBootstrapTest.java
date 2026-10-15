package ru.hgd.sdlc.runtime.application;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RunWorkspaceBootstrapTest {

    @TempDir
    Path tempDir;

    @Test
    void bootstrapDoesNotMaterializeCodexSettingsJsonBeforeAiNodeExecution() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = configuredSettings();
        Mockito.when(settingsService.isRuntimeAgentSettingsJsonEnabled("codex")).thenReturn(true);
        Mockito.when(settingsService.getRuntimeAgentSettingsJson("codex")).thenReturn("{\n  \"env\": {}\n}\n");

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);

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
                runRepositoryWorkspaceService,
                Mockito.mock(RunRepositoryRepository.class),
                new RepositoryRulesBootstrapSection()
        );

        Path runWorkspaceRoot = tempDir.resolve("run-codex");
        Path projectRoot = runWorkspaceRoot.resolve("main");
        Files.createDirectories(projectRoot.resolve(".git"));

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(runWorkspaceRoot.toString())
                .flowSnapshotJson("{\"coding_agent\":\"codex\"}")
                .featureRequest("Implement codex support")
                .contextFileManifestJson("[]")
                .build();
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(new RunRepositoryWorkspace(
                run.getId(),
                "main",
                projectRoot,
                "https://example.com/repo.git",
                "main",
                "codex/test",
                null
        )));

        bootstrap.ensureWorkspacePrepared(run);

        Path settingsPath = runWorkspaceRoot.resolve(".codex").resolve("settings.json");
        Assertions.assertFalse(Files.exists(settingsPath));
    }

    @Test
    void materializeAgentSettingsJsonWritesOpenCodeProjectConfig() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = configuredSettings();
        Mockito.when(settingsService.isRuntimeAgentSettingsJsonEnabled("opencode")).thenReturn(true);
        Mockito.when(settingsService.getRuntimeAgentSettingsJson("opencode")).thenReturn("{\n  \"$schema\": \"https://opencode.ai/config.json\"\n}\n");
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                Mockito.mock(WorkBranchService.class),
                settingsService,
                workspaceFs,
                workspacePort,
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(RunStateTxService.class),
                auditTxService,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                new RunWorkspacePaths(settingsService, workspaceFs),
                Mockito.mock(RunRepositoryWorkspaceService.class),
                Mockito.mock(RunRepositoryRepository.class),
                new RepositoryRulesBootstrapSection()
        );

        Path projectRoot = tempDir.resolve("opencode-project");
        Files.createDirectories(projectRoot);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .flowSnapshotJson("{\"coding_agent\":\"opencode\"}")
                .build();

        bootstrap.materializeAgentSettingsJson(run, projectRoot);

        Path opencodeConfigPath = projectRoot.resolve("opencode.json");
        Assertions.assertTrue(Files.exists(opencodeConfigPath));
        Assertions.assertEquals("{\n  \"$schema\": \"https://opencode.ai/config.json\"\n}\n", Files.readString(opencodeConfigPath));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".opencode/settings.json")));
        Mockito.verify(auditTxService).appendAudit(
                Mockito.eq(run.getId()),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.eq("agent_settings_json_materialized"),
                Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"),
                Mockito.argThat(payload -> ((java.util.Map<?, ?>) payload).get("path").toString().endsWith("opencode.json"))
        );
    }

    @Test
    void checkoutBootstrapDoesNotTransitionWorkspaceIntoAgentRuntimeView() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = configuredSettings();
        Mockito.when(settingsService.isRuntimeAgentSettingsJsonEnabled("qwen")).thenReturn(true);
        Mockito.when(settingsService.getRuntimeAgentSettingsJson("qwen")).thenReturn("{\"mode\":\"runtime\"}\n");

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);
        WorkBranchService workBranchService = Mockito.mock(WorkBranchService.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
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
                runRepositoryWorkspaceService,
                runRepositoryRepository,
                new RepositoryRulesBootstrapSection()
        );

        Path runWorkspaceRoot = tempDir.resolve("run-qwen");
        Path projectRoot = runWorkspaceRoot.resolve("main");
        Files.createDirectories(runWorkspaceRoot);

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
                        .status(ProjectStatus.ACTIVE)
                        .rulesBootstrapMarkdown("# Project rules\n")
                        .createdAt(Instant.parse("2026-06-25T12:00:00Z"))
                        .updatedAt(Instant.parse("2026-06-25T12:00:00Z"))
                        .build()
        ));
        RunRepositoryWorkspace mainWorkspace = new RunRepositoryWorkspace(
                run.getId(),
                "main",
                projectRoot,
                "https://example.com/repo.git",
                "main",
                "codex/test",
                null
        );
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(mainWorkspace));
        Mockito.when(workBranchService.runGitCheckout(Mockito.eq(run), Mockito.eq(mainWorkspace)))
                .thenAnswer(invocation -> {
                    Files.createDirectories(projectRoot.resolve(".git"));
                    return new ru.hgd.sdlc.application.execution.result.CommandResult(0, "", "", "stdout", "stderr");
                });
        Mockito.when(workBranchService.readGitHead(Mockito.any(), Mockito.eq(projectRoot))).thenReturn("abc123");

        bootstrap.ensureWorkspacePrepared(run);

        Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(".git")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve(".git")));
        Assertions.assertTrue(Files.exists(runWorkspaceRoot.resolve(".hgsdlc/nodes")));
        String qwenRules = Files.readString(runWorkspaceRoot.resolve("QWEN.md"));
        Assertions.assertTrue(qwenRules.contains("# HGSDLC Runtime Rules"));
        Assertions.assertTrue(qwenRules.contains("# Project rules"));
        Assertions.assertTrue(qwenRules.contains("main/AGENTS.md"));
        Assertions.assertTrue(qwenRules.contains("main/GIGACODE.md"));
        Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(".qwen/settings.json")));
        // Run diff baseline is captured from HEAD right after checkout, before any node runs.
        Mockito.verify(runStateTxService).recordBaseHeadSha(run.getId(), "abc123");
    }

    @Test
    void bootstrapChecksOutEveryRunRepositoryUnderAliasFolderAndAuditsOneOperation() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = configuredSettings();
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("qwen");

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);
        WorkBranchService workBranchService = Mockito.mock(WorkBranchService.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                workBranchService,
                settingsService,
                workspaceFs,
                workspacePort,
                projectRepository,
                runStateTxService,
                auditTxService,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                runWorkspacePaths,
                runRepositoryWorkspaceService,
                runRepositoryRepository,
                new RepositoryRulesBootstrapSection()
        );

        Path runWorkspaceRoot = tempDir.resolve("run-multirepo");
        Path mainRoot = runWorkspaceRoot.resolve("main");
        Path frontendRoot = runWorkspaceRoot.resolve("frontend");
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .workspaceRoot(runWorkspaceRoot.toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}")
                .targetBranch("main")
                .workBranch("codex/test")
                .featureRequest("Implement multirepo bootstrap")
                .contextFileManifestJson("[]")
                .build();
        RunRepositoryWorkspace mainWorkspace = new RunRepositoryWorkspace(
                run.getId(),
                "main",
                mainRoot,
                "https://example.com/main.git",
                "main",
                "codex/test",
                null
        );
        RunRepositoryWorkspace frontendWorkspace = new RunRepositoryWorkspace(
                run.getId(),
                "frontend",
                frontendRoot,
                "https://example.com/frontend.git",
                "main",
                "codex/test",
                null
        );
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run))
                .thenReturn(List.of(mainWorkspace, frontendWorkspace));
        Mockito.when(projectRepository.findById(run.getProjectId())).thenReturn(Optional.of(
                Project.builder()
                        .id(run.getProjectId())
                        .name("demo")
                        .status(ProjectStatus.ACTIVE)
                        .createdAt(Instant.parse("2026-06-25T12:00:00Z"))
                        .updatedAt(Instant.parse("2026-06-25T12:00:00Z"))
                        .build()
        ));
        Mockito.when(workBranchService.runGitCheckout(Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class)))
                .thenAnswer(invocation -> {
                    RunRepositoryWorkspace repository = invocation.getArgument(1);
                    Files.createDirectories(repository.root().resolve(".git"));
                    return new ru.hgd.sdlc.application.execution.result.CommandResult(0, "", "", "stdout", "stderr");
                });
        Mockito.when(workBranchService.readGitHead(Mockito.eq(run), Mockito.eq(mainRoot))).thenReturn("main-head");
        Mockito.when(workBranchService.readGitHead(Mockito.eq(run), Mockito.eq(frontendRoot))).thenReturn("frontend-head");

        bootstrap.ensureWorkspacePrepared(run);

        Assertions.assertTrue(Files.exists(mainRoot.resolve(".git")));
        Assertions.assertTrue(Files.exists(frontendRoot.resolve(".git")));
        String qwenRules = Files.readString(runWorkspaceRoot.resolve("QWEN.md"));
        Assertions.assertTrue(qwenRules.contains("- main:"));
        Assertions.assertTrue(qwenRules.contains("- frontend:"));
        Assertions.assertFalse(qwenRules.contains("- backend:"));
        Mockito.verify(runRepositoryRepository).recordBaseHeadSha(run.getId(), "main", "main-head");
        Mockito.verify(runRepositoryRepository).recordBaseHeadSha(run.getId(), "frontend", "frontend-head");
        Mockito.verify(runStateTxService).recordBaseHeadSha(run.getId(), "main-head");
        Mockito.verify(auditTxService).appendAudit(
                Mockito.eq(run.getId()),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.eq("checkout_finished"),
                Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"),
                Mockito.argThat(payload -> ((List<?>) ((java.util.Map<?, ?>) payload).get("repositories")).size() == 2)
        );
    }

    @Test
    void bootstrapWritesUserCtxEntriesToContextManifestAndKeepsFilesOnReentry() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        SettingsService settingsService = configuredSettings();
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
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
                new RunWorkspacePaths(settingsService, workspaceFs),
                runRepositoryWorkspaceService,
                Mockito.mock(RunRepositoryRepository.class),
                new RepositoryRulesBootstrapSection()
        );

        Path runWorkspaceRoot = tempDir.resolve("run-userctx");
        Path userFile = runWorkspaceRoot.resolve(".hgsdlc/user_ctx/spec.md");
        Files.createDirectories(userFile.getParent());
        Files.writeString(userFile, "# Spec\n", StandardCharsets.UTF_8);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(runWorkspaceRoot.toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}")
                .featureRequest("Keep user files")
                .contextFileManifestJson("[\".hgsdlc/user_ctx/spec.md\", \".hgsdlc/user_ctx/data.xlsx.csv\"]")
                .build();
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of());

        bootstrap.ensureWorkspacePrepared(run);

        String manifest = Files.readString(runWorkspaceRoot.resolve(".hgsdlc/context/context-manifest.json"));
        Assertions.assertTrue(manifest.contains(".hgsdlc/user_ctx/spec.md"));
        Assertions.assertTrue(manifest.contains(".hgsdlc/user_ctx/data.xlsx.csv"));
        Assertions.assertEquals("# Spec\n", Files.readString(userFile));

        bootstrap.ensureWorkspacePrepared(run);

        Assertions.assertEquals("# Spec\n", Files.readString(userFile));
    }
    private SettingsService configuredSettings() {
        SettingsService settings = Mockito.mock(SettingsService.class);
        var agents = AgentTemplateLoaderTestSupport.fromApplicationConfig();
        Mockito.when(settings.getRuntimeCodingAgent()).thenReturn(agents.defaultCodingAgent());
        Mockito.when(settings.isSupportedCodingAgent(Mockito.anyString()))
                .thenAnswer(call -> agents.isSupported(call.getArgument(0)));
        Mockito.when(settings.getAgentRulesFile(Mockito.anyString()))
                .thenAnswer(call -> agents.rulesFile(call.getArgument(0)));
        Mockito.when(settings.getAgentSettingsPath(Mockito.any(), Mockito.anyString()))
                .thenAnswer(call -> agents.settingsPath(call.getArgument(0), call.getArgument(1)));
        Mockito.when(settings.getAgentPrivatePaths(Mockito.anyString(), Mockito.any(), Mockito.any()))
                .thenAnswer(call -> agents.privatePaths(call.getArgument(0), call.getArgument(1), call.getArgument(2)));
        Mockito.when(settings.getAllAgentPrivatePaths(Mockito.any(), Mockito.any()))
                .thenAnswer(call -> agents.supportedAgents().stream()
                        .flatMap(id -> agents.privatePaths(id, call.getArgument(0), call.getArgument(1)).stream()).distinct().toList());
        return settings;
    }
}
