package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.agent.profile.AgentProfileLoader;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.AuditTxService;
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
import ru.hgd.sdlc.application.settings.AgentProjectSettings;
import ru.hgd.sdlc.application.settings.AgentWorkspaceConfiguration;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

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

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "codex", "claude"})
    void bootstrapSkipsRulesAndAuditWhenTemplateIsBlank(String agent) throws Exception {
        ProjectRepository projects = Mockito.mock(ProjectRepository.class);
        AuditTxService audit = Mockito.mock(AuditTxService.class);
        UUID projectId = UUID.randomUUID();
        Mockito.when(projects.findById(projectId)).thenReturn(Optional.of(
                Project.builder().id(projectId).rulesBootstrapMarkdown("  \n\t ").build()));
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        AgentWorkspaceConfiguration agentSettings = Mockito.mock(AgentWorkspaceConfiguration.class);
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(tempDir::toString, workspaceFs);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);

        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                Mockito.mock(WorkBranchService.class),
                agentSettings,
                workspaceFs,
                workspacePort,
                projects,
                audit,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                runWorkspacePaths,
                runRepositoryWorkspaceService,
                Mockito.mock(RunRepositoryRepository.class),
                new RepositoryRulesBootstrapSection(),
                profile("codex: {settings: {model: runtime}}")
        );

        Path runWorkspaceRoot = tempDir.resolve("run-codex");
        Path projectRoot = runWorkspaceRoot.resolve("main");
        Files.createDirectories(projectRoot.resolve(".git"));

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot(runWorkspaceRoot.toString())
                .projectId(projectId)
                .flowSnapshotJson("{\"coding_agent\":\"" + agent + "\"}")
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

        Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(agent.toUpperCase(java.util.Locale.ROOT) + ".md")));
        Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve("AGENTS.md")));
        Mockito.verify(audit, Mockito.never()).appendAudit(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("bootstrap_rules_materialized"), Mockito.any(), Mockito.any(), Mockito.any());
        Path settingsPath = runWorkspaceRoot.resolve("." + agent).resolve("settings.json");
        Assertions.assertFalse(Files.exists(settingsPath));
    }

    private final AgentProjectSettings projectSettings = agent -> null;

    private AgentProjectSettings profile(String yaml) throws Exception {
        Path path = Files.writeString(tempDir.resolve("worker.yaml"), yaml);
        var selected = AgentProfileLoader.load(path.toString(), "profile", false);
        return agent -> {
            var settings = selected.settings(agent);
            return settings == null ? null : settings.toString();
        };
    }

    private RunWorkspaceBootstrap bootstrap(AgentProjectSettings settings) {
        var workspace = new DefaultWorkspaceAdapter();
        var fs = new WorkspaceFs(workspace);
        var json = new ObjectMapper();
        return new RunWorkspaceBootstrap(Mockito.mock(WorkBranchService.class),
                Mockito.mock(AgentWorkspaceConfiguration.class), fs, workspace,
                Mockito.mock(ProjectRepository.class), Mockito.mock(AuditTxService.class), new JsonPayloads(json), json,
                new RunWorkspacePaths(tempDir::toString, fs), Mockito.mock(RunRepositoryWorkspaceService.class),
                Mockito.mock(RunRepositoryRepository.class), new RepositoryRulesBootstrapSection(), settings);
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "codex", "claude"})
    void materializesOnlySelectedSettingsAndRemovesStaleFileOnReentry(String agent) throws Exception {
        Files.writeString(tempDir.resolve("private-source"), "fixture-secret");
        var settings = profile("""
                qwen:
                  settings: {model: qwen-test}
                  connection: {baseUrl: https://gateway.invalid, apiKeyFile: private-source, defaultModel: initial}
                gigacode:
                  settings: {model: gigacode-test}
                  connection: {baseUrl: https://gateway.invalid, apiKeyFile: private-source, defaultModel: initial}
                codex:
                  settings: {model: codex-test}
                  connection: {baseUrl: https://gateway.invalid, apiKeyFile: private-source, defaultModel: initial}
                claude:
                  settings: {model: claude-test}
                  connection: {baseUrl: https://gateway.invalid, apiKeyFile: private-source, defaultModel: initial}
                """);
        var bootstrap = bootstrap(settings);
        Path a = tempDir.resolve("a");
        Path b = tempDir.resolve("b");
        Path path = bootstrap.materializeAgentProjectSettings(agent, a);
        Path other = bootstrap.materializeAgentProjectSettings(agent, b);
        Assertions.assertEquals(a.resolve("." + agent + "/settings.json"), path);
        var json = new ObjectMapper();
        var expected = json.createObjectNode().put("model", agent + "-test");
        Assertions.assertEquals(expected, json.readTree(path.toFile()));
        Files.writeString(path, "{bad local data");
        bootstrap.materializeAgentProjectSettings(agent, a);
        Assertions.assertEquals(expected, json.readTree(path.toFile()));

        var missing = bootstrap(profile("claude".equals(agent) ? "codex: {}" : "claude: {}"));
        Assertions.assertNull(missing.materializeAgentProjectSettings(agent, a));
        Assertions.assertFalse(Files.exists(path));
        Assertions.assertNull(missing.materializeAgentProjectSettings(agent, a));
        Assertions.assertEquals(expected, json.readTree(other.toFile()));
        try (var files = Files.walk(b)) {
            Assertions.assertEquals(List.of(other), files.filter(Files::isRegularFile).toList());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesLinkedSettingsAndDirectoriesEvenWhenClearingFiles(boolean directory) throws Exception {
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        Path original = Files.writeString(outside.resolve("settings.json"), "original");
        Path run = Files.createDirectory(tempDir.resolve("run"));
        Path dir = run.resolve(".claude");
        if (directory) Files.createSymbolicLink(dir, outside);
        else Files.createSymbolicLink(Files.createDirectory(dir).resolve("settings.json"), original);
        for (String yaml : List.of("claude: {settings: {language: French}}", "codex: {}")) {
            var bootstrap = bootstrap(profile(yaml));
            Assertions.assertThrows(ValidationException.class, () -> bootstrap.materializeAgentProjectSettings("claude", run));
            Assertions.assertEquals("original", Files.readString(original));
            Assertions.assertTrue(Files.isSymbolicLink(directory ? dir : dir.resolve("settings.json")));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void profileCannotAddUnrelatedMcpServers(String agent) throws Exception {
        var bootstrap = bootstrap(profile(agent + ": {settings: {mode: runtime, mcp: {allowed: [legacy]}}}"));
        Path stale = Files.createDirectories(tempDir.resolve("." + agent)).resolve("settings.json");
        Files.writeString(stale, """
                {"mcpServers":{"legacy":{"command":"obsolete"}}}
                """);
        var file = bootstrap.materializeAgentProjectSettings(agent, tempDir);
        var mapper = new ObjectMapper();
        Assertions.assertEquals(mapper.readTree("{\"mode\":\"runtime\"}"), mapper.readTree(file.toFile()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void filtersServerDefinitionsAtTheProjectSettingsBoundary(String agent) throws Exception {
        var bootstrap = bootstrap(id -> """
                {"mode":"runtime","mcpServers":{"legacy":{"command":"obsolete"}},"mcp":{"allowed":["legacy"]}}
                """);
        var file = bootstrap.materializeAgentProjectSettings(agent, tempDir);
        var mapper = new ObjectMapper();
        Assertions.assertEquals(mapper.readTree("{\"mode\":\"runtime\"}"), mapper.readTree(file.toFile()));
    }

    @Test
    void checkoutBootstrapDoesNotTransitionWorkspaceIntoAgentRuntimeView() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        AgentWorkspaceConfiguration agentSettings = Mockito.mock(AgentWorkspaceConfiguration.class);
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(tempDir::toString, workspaceFs);
        WorkBranchService workBranchService = Mockito.mock(WorkBranchService.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                workBranchService,
                agentSettings,
                workspaceFs,
                workspacePort,
                projectRepository,
                Mockito.mock(AuditTxService.class),
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                runWorkspacePaths,
                runRepositoryWorkspaceService,
                runRepositoryRepository,
                new RepositoryRulesBootstrapSection(),
                profile("qwen: {settings: {model: runtime}}")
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
    }

    @Test
    void bootstrapChecksOutEveryRunRepositoryUnderAliasFolderAndAuditsOneOperation() throws Exception {
        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        AgentWorkspaceConfiguration agentSettings = Mockito.mock(AgentWorkspaceConfiguration.class);
        Mockito.when(agentSettings.getRuntimeCodingAgent()).thenReturn("qwen");

        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(tempDir::toString, workspaceFs);
        WorkBranchService workBranchService = Mockito.mock(WorkBranchService.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                workBranchService,
                agentSettings,
                workspaceFs,
                workspacePort,
                projectRepository,
                auditTxService,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                runWorkspacePaths,
                runRepositoryWorkspaceService,
                runRepositoryRepository,
                new RepositoryRulesBootstrapSection(),
                projectSettings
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
                        .rulesBootstrapMarkdown("# Project rules")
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
        AgentWorkspaceConfiguration agentSettings = Mockito.mock(AgentWorkspaceConfiguration.class);
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
                Mockito.mock(WorkBranchService.class),
                agentSettings,
                workspaceFs,
                workspacePort,
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(AuditTxService.class),
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                new RunWorkspacePaths(tempDir::toString, workspaceFs),
                runRepositoryWorkspaceService,
                Mockito.mock(RunRepositoryRepository.class),
                new RepositoryRulesBootstrapSection(),
                projectSettings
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
}
