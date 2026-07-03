package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

class AgentWorkspaceQuarantineServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void quarantineForQwenTouchesOnlyQwenPaths() throws Exception {
        Path projectRoot = tempDir.resolve("project");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");
        createAgentFiles(projectRoot, "claude", "CLAUDE.md");
        createAgentFiles(projectRoot, "gigacode", "GIGACODE.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        service.quarantineCurrentAgentWorkspace(runForAgent("qwen"), projectRoot);

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("AGENT.md")));

        Assertions.assertTrue(Files.exists(projectRoot.resolve(".claude")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("CLAUDE.md")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve(".gigacode")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("GIGACODE.md")));

        Path quarantineRoot = projectRoot.resolve(".hgsdlc/quarantine/original");
        Assertions.assertTrue(Files.exists(quarantineRoot.resolve(".qwen")));
        Assertions.assertTrue(Files.exists(quarantineRoot.resolve("QWEN.md")));
        Assertions.assertTrue(Files.exists(quarantineRoot.resolve("AGENT.md")));
        Assertions.assertFalse(Files.exists(quarantineRoot.resolve(".claude")));
        Assertions.assertFalse(Files.exists(quarantineRoot.resolve(".gigacode")));

        String manifest = Files.readString(projectRoot.resolve(".hgsdlc/quarantine/quarantine.json"), StandardCharsets.UTF_8);
        Assertions.assertTrue(manifest.contains("\"agent\" : \"qwen\""));
        Assertions.assertFalse(manifest.contains("\"agent\" : \"claude\""));
        Assertions.assertFalse(manifest.contains("\"agent\" : \"gigacode\""));
    }

    @Test
    void quarantineForClaudeTouchesOnlyClaudePaths() throws Exception {
        Path projectRoot = tempDir.resolve("project-claude");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");
        createAgentFiles(projectRoot, "claude", "CLAUDE.md");
        createAgentFiles(projectRoot, "gigacode", "GIGACODE.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("claude");
        service.quarantineCurrentAgentWorkspace(runForAgent("claude"), projectRoot);

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".claude")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("CLAUDE.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("AGENT.md")));

        Assertions.assertTrue(Files.exists(projectRoot.resolve(".qwen")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve(".gigacode")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("GIGACODE.md")));
    }

    @Test
    void quarantineForGigacodeTouchesOnlyGigacodePaths() throws Exception {
        Path projectRoot = tempDir.resolve("project-giga");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");
        createAgentFiles(projectRoot, "claude", "CLAUDE.md");
        createAgentFiles(projectRoot, "gigacode", "GIGACODE.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(runForAgent("gigacode"), projectRoot);

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("GIGACODE.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("AGENT.md")));

        Assertions.assertTrue(Files.exists(projectRoot.resolve(".qwen")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve(".claude")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("CLAUDE.md")));
    }

    @Test
    void quarantineForCodexTouchesOnlyCodexPaths() throws Exception {
        Path projectRoot = tempDir.resolve("project-codex");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");
        createAgentFiles(projectRoot, "codex", "CODEX.md");
        Files.writeString(projectRoot.resolve("AGENTS.md"), "codex shared", StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("codex");
        service.quarantineCurrentAgentWorkspace(runForAgent("codex"), projectRoot);

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".codex")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("CODEX.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("AGENTS.md")));

        Assertions.assertTrue(Files.exists(projectRoot.resolve(".qwen")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
    }

    @Test
    void restoreForPublishIsIdempotent() throws Exception {
        Path projectRoot = tempDir.resolve("project-restore");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");

        Path qwenDirOriginalFile = projectRoot.resolve(".qwen/original.txt");
        String originalDirContent = Files.readString(qwenDirOriginalFile, StandardCharsets.UTF_8);
        String originalQwenMd = Files.readString(projectRoot.resolve("QWEN.md"), StandardCharsets.UTF_8);
        String originalAgentMd = Files.readString(projectRoot.resolve("AGENT.md"), StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        RunEntity run = runForAgent("qwen");
        service.quarantineCurrentAgentWorkspace(run, projectRoot);

        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/runtime.txt"), "runtime", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("QWEN.md"), "runtime qwen", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("AGENT.md"), "runtime agent", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);
        service.restoreForPublish(run, projectRoot);

        Assertions.assertEquals(originalDirContent, Files.readString(projectRoot.resolve(".qwen/original.txt"), StandardCharsets.UTF_8));
        Assertions.assertEquals(originalQwenMd, Files.readString(projectRoot.resolve("QWEN.md"), StandardCharsets.UTF_8));
        Assertions.assertEquals(originalAgentMd, Files.readString(projectRoot.resolve("AGENT.md"), StandardCharsets.UTF_8));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen/runtime.txt")));

        String manifest = Files.readString(projectRoot.resolve(".hgsdlc/quarantine/quarantine.json"), StandardCharsets.UTF_8);
        Assertions.assertTrue(manifest.contains("\"state\" : \"RESTORED\""));
    }

    @Test
    void restoreForPublishThrowsWhenOriginalCannotBeRecovered() throws Exception {
        Path projectRoot = tempDir.resolve("project-fail");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        RunEntity run = runForAgent("qwen");
        service.quarantineCurrentAgentWorkspace(run, projectRoot);

        deleteRecursively(projectRoot.resolve(".hgsdlc/quarantine/original/.qwen"));
        deleteRecursively(projectRoot.resolve(".hgsdlc/quarantine/original/QWEN.md"));
        deleteRecursively(projectRoot.resolve(".hgsdlc/quarantine/original/AGENT.md"));

        Assertions.assertThrows(ValidationException.class, () -> service.restoreForPublish(run, projectRoot));
    }

    @Test
    void projectOnlyPolicyKeepsAgentMarkdownFilesInProjectRoot() throws Exception {
        Path projectRoot = tempDir.resolve("project-project-only");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        service.quarantineCurrentAgentWorkspace(runForAgent("qwen"), projectRoot, "project_only");

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("AGENT.md")));

        Path quarantineRoot = projectRoot.resolve(".hgsdlc/quarantine/original");
        Assertions.assertTrue(Files.exists(quarantineRoot.resolve(".qwen")));
        Assertions.assertFalse(Files.exists(quarantineRoot.resolve("QWEN.md")));
        Assertions.assertFalse(Files.exists(quarantineRoot.resolve("AGENT.md")));
    }

    @ParameterizedTest
    @CsvSource({"flow_only", "project_only", "smart"})
    void restoreRollsBackRuntimeCreatedAgentDirWhenProjectHadNone(String rulesPolicy) throws Exception {
        Path projectRoot = tempDir.resolve("project-no-gigacode-" + rulesPolicy);
        Files.createDirectories(projectRoot);
        // The project ships its own markdown rules but no .gigacode directory.
        Files.writeString(projectRoot.resolve("GIGACODE.md"), "project rules\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("AGENT.md"), "project agent\n", StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", rulesPolicy);
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, rulesPolicy);

        // The runtime materializes its own .gigacode (injected skills) during the node run.
        Files.createDirectories(projectRoot.resolve(".gigacode/skills/aidlc-reverse-engineering"));
        Files.writeString(
                projectRoot.resolve(".gigacode/skills/aidlc-reverse-engineering/SKILL.md"),
                "runtime skill\n",
                StandardCharsets.UTF_8
        );

        service.restoreForPublish(run, projectRoot);
        // Idempotent: a second restore must not resurrect or fail.
        service.restoreForPublish(run, projectRoot);

        // .gigacode must be rolled back to its initial (absent) state regardless of rules_policy —
        // the flow must not leave its own changes in the agent config dir at commit time.
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")));
    }

    @ParameterizedTest
    @CsvSource({
            "qwen,QWEN.md",
            "claude,CLAUDE.md",
            "gigacode,GIGACODE.md",
            "codex,CODEX.md"
    })
    void restoreRollsBackRuntimeCreatedAgentDirForEverySupportedAgent(
            String agent,
            String markdownName
    ) throws Exception {
        Path projectRoot = tempDir.resolve("no-agent-dir-" + agent);
        Files.createDirectories(projectRoot);
        // Project owns its rules markdown but has no agent config directory.
        Files.writeString(projectRoot.resolve(markdownName), "project rules\n", StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent(agent, "project_only");
        RunEntity run = runForAgent(agent);
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        Path agentDir = projectRoot.resolve("." + agent);
        Files.createDirectories(agentDir.resolve("skills/some-skill"));
        Files.writeString(agentDir.resolve("skills/some-skill/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);

        Assertions.assertFalse(Files.exists(agentDir), "runtime-created ." + agent + " must be removed");
        // project_only keeps the project-owned markdown rules untouched.
        Assertions.assertEquals("project rules\n", Files.readString(projectRoot.resolve(markdownName), StandardCharsets.UTF_8));
    }

    @Test
    void restoreRemovesRuntimeWrittenMarkdownWhenProjectHadNoneUnderFlowOnly() throws Exception {
        Path projectRoot = tempDir.resolve("flow-only-no-md");
        Files.createDirectories(projectRoot);
        // Project has neither the agent rules file nor the config dir.

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "flow_only");
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "flow_only");

        // Under flow_only the runtime injects its own rules file and config dir.
        Files.writeString(projectRoot.resolve("GIGACODE.md"), "flow rules\n", StandardCharsets.UTF_8);
        Files.createDirectories(projectRoot.resolve(".gigacode/skills"));
        Files.writeString(projectRoot.resolve(".gigacode/skills/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);

        // All quarantine targets the runtime created must be gone — flow rules must not leak into the commit.
        Assertions.assertFalse(Files.exists(projectRoot.resolve("GIGACODE.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")));
    }

    @Test
    void gitTrackedProjectStaysCleanAfterRuntimeCreatedAgentDirRollback() throws Exception {
        Path projectRoot = initGitRepo("git-no-gigacode");
        Files.writeString(projectRoot.resolve("README.md"), "baseline\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "project_only");
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        Files.createDirectories(projectRoot.resolve(".gigacode/skills"));
        Files.writeString(projectRoot.resolve(".gigacode/skills/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")));
        // Nothing about .gigacode may remain in the working tree or index — it must never reach a commit.
        Assertions.assertEquals("", gitOutput(projectRoot, "status", "--porcelain", "--", ".gigacode"));
    }

    @Test
    void projectOwnedTrackedAgentDirIsRestoredUnchangedAfterAgentEdits() throws Exception {
        Path projectRoot = initGitRepo("git-project-owned-gigacode");
        Files.createDirectories(projectRoot.resolve(".gigacode"));
        Files.writeString(projectRoot.resolve(".gigacode/config.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "project_only");
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        // The agent edits the project-owned config and drops its own skills into the dir.
        Files.createDirectories(projectRoot.resolve(".gigacode/skills"));
        Files.writeString(projectRoot.resolve(".gigacode/config.json"), "{\"mode\":\"runtime\"}\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve(".gigacode/skills/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);

        // The project's own tracked .gigacode must come back byte-for-byte, runtime additions gone, index clean.
        Assertions.assertEquals(
                "{\"mode\":\"project\"}\n",
                Files.readString(projectRoot.resolve(".gigacode/config.json"), StandardCharsets.UTF_8)
        );
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode/skills")));
        Assertions.assertEquals("", gitOutput(projectRoot, "status", "--porcelain", "--", ".gigacode"));
    }

    @Test
    void trackedOriginalReturnsToIndexEvenWhenAgentAddsItToGitignoreDuringRun() throws Exception {
        Path projectRoot = initGitRepo("git-gitignore-during-run");
        Files.createDirectories(projectRoot.resolve(".gigacode"));
        Files.writeString(projectRoot.resolve(".gigacode/config.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "project_only");
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        // The agent ignores its own config dir during the run; a plain `git add` on restore would
        // skip it and leave the tracked original staged as deleted.
        Files.writeString(projectRoot.resolve(".gitignore"), ".gigacode/\n", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);

        // Force-add must bring the tracked original back to the index: no spurious deletion remains.
        Assertions.assertEquals(
                "{\"mode\":\"project\"}\n",
                Files.readString(projectRoot.resolve(".gigacode/config.json"), StandardCharsets.UTF_8)
        );
        Assertions.assertEquals("", gitOutput(projectRoot, "status", "--porcelain", "--", ".gigacode"));
    }

    @Test
    void reworkLoopKeepsAbsentAgentDirAbsentAcrossMultipleCycles() throws Exception {
        Path projectRoot = tempDir.resolve("rework-loop");
        Files.createDirectories(projectRoot);
        Files.writeString(projectRoot.resolve("GIGACODE.md"), "project rules\n", StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "project_only");
        RunEntity run = runForAgent("gigacode");

        for (int cycle = 0; cycle < 3; cycle++) {
            service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");
            Files.createDirectories(projectRoot.resolve(".gigacode/skills"));
            Files.writeString(projectRoot.resolve(".gigacode/skills/SKILL.md"), "runtime-" + cycle + "\n", StandardCharsets.UTF_8);
            service.restoreForPublish(run, projectRoot);
            Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")), "dir must be absent after cycle " + cycle);
        }
        Assertions.assertEquals("project rules\n", Files.readString(projectRoot.resolve("GIGACODE.md"), StandardCharsets.UTF_8));
    }

    @Test
    void restoreDoesNotTouchOtherAgentsDirs() throws Exception {
        Path projectRoot = tempDir.resolve("multi-agent-dirs");
        Files.createDirectories(projectRoot);
        // Unrelated agents' dirs that already exist in the project.
        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/keep.txt"), "qwen\n", StandardCharsets.UTF_8);
        Files.createDirectories(projectRoot.resolve(".claude"));
        Files.writeString(projectRoot.resolve(".claude/keep.txt"), "claude\n", StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "project_only");
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        Files.createDirectories(projectRoot.resolve(".gigacode/skills"));
        Files.writeString(projectRoot.resolve(".gigacode/skills/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        service.restoreForPublish(run, projectRoot);

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")));
        // Only the run's own agent paths may be touched; other agents' dirs stay intact.
        Assertions.assertEquals("qwen\n", Files.readString(projectRoot.resolve(".qwen/keep.txt"), StandardCharsets.UTF_8));
        Assertions.assertEquals("claude\n", Files.readString(projectRoot.resolve(".claude/keep.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void bestEffortRestoreRemovesRuntimeCreatedAgentDir() throws Exception {
        Path projectRoot = tempDir.resolve("best-effort-runtime-owned");
        Files.createDirectories(projectRoot);
        Files.writeString(projectRoot.resolve("GIGACODE.md"), "project rules\n", StandardCharsets.UTF_8);

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("gigacode", "project_only");
        RunEntity run = runForAgent("gigacode");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        Files.createDirectories(projectRoot.resolve(".gigacode/skills"));
        Files.writeString(projectRoot.resolve(".gigacode/skills/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        // The crash/cancel cleanup path must roll the dir back too, without throwing.
        Assertions.assertDoesNotThrow(() -> service.restoreBestEffort(run, projectRoot));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".gigacode")));
    }

    @Test
    void smartPolicyQuarantinesMarkdownWhenFlowHasRules() throws Exception {
        Path projectRoot = tempDir.resolve("project-smart-with-rules");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        service.quarantineCurrentAgentWorkspace(runForAgentWithRules("qwen", true), projectRoot, "smart");

        Assertions.assertFalse(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve("AGENT.md")));
    }

    @Test
    void smartPolicyKeepsMarkdownWhenFlowHasNoRules() throws Exception {
        Path projectRoot = tempDir.resolve("project-smart-no-rules");
        Files.createDirectories(projectRoot);
        createAgentFiles(projectRoot, "qwen", "QWEN.md");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        service.quarantineCurrentAgentWorkspace(runForAgentWithRules("qwen", false), projectRoot, "smart");

        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertTrue(Files.exists(projectRoot.resolve("AGENT.md")));
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen")));
    }

    @ParameterizedTest
    @CsvSource({
            "qwen,.qwen/settings.json,QWEN.md",
            "claude,.claude/settings.json,CLAUDE.md",
            "gigacode,.gigacode/settings.json,GIGACODE.md",
            "codex,.codex/settings.json,CODEX.md"
    })
    void prepareGitCleanViewRestoresTrackedAgentRootsForEverySupportedAgent(
            String agent,
            String settingsPath,
            String markdownName
    ) throws Exception {
        Path projectRoot = initGitRepo("tracked-" + agent);
        Files.createDirectories(projectRoot.resolve(Path.of(settingsPath).getParent()));
        Files.writeString(projectRoot.resolve(settingsPath), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve(markdownName), "tracked-" + agent + "\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent(agent);
        RunEntity run = runForAgent(agent);
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "flow_only");
        Files.createDirectories(projectRoot.resolve(Path.of(settingsPath).getParent()));
        Files.writeString(projectRoot.resolve(settingsPath), "{\"mode\":\"runtime\"}\n", StandardCharsets.UTF_8);

        service.prepareGitCleanView(run, projectRoot);

        Assertions.assertEquals(
                "{\"mode\":\"project\"}\n",
                Files.readString(projectRoot.resolve(settingsPath), StandardCharsets.UTF_8)
        );
        Assertions.assertEquals(
                "tracked-" + agent + "\n",
                Files.readString(projectRoot.resolve(markdownName), StandardCharsets.UTF_8)
        );
    }

    @Test
    void prepareGitCleanViewFailsWhenTrackedOriginalWasLost() throws Exception {
        Path projectRoot = initGitRepo("missing-tracked");
        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        RunEntity run = runForAgent("qwen");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");
        deleteRecursively(projectRoot.resolve(".hgsdlc/quarantine/original/.qwen"));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.prepareGitCleanView(run, projectRoot)
        );
        Assertions.assertTrue(ex.getMessage().contains("Missing tracked quarantine source"));
    }

    @Test
    void prepareGitCleanViewKeepsNestedTrackedFilesWhenRuntimeOwnedPathIsInsideRestoredRoot() throws Exception {
        Path projectRoot = initGitRepo("nested-tracked");
        Files.createDirectories(projectRoot.resolve(".qwen/skills/project-analysis"));
        Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve(".qwen/skills/project-analysis/SKILL.md"), "tracked-skill\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        RunEntity run = runForAgent("qwen");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");
        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"mode\":\"runtime\"}\n", StandardCharsets.UTF_8);
        service.prepareGitCleanView(run, projectRoot);

        Assertions.assertEquals(
                "tracked-skill\n",
                Files.readString(projectRoot.resolve(".qwen/skills/project-analysis/SKILL.md"), StandardCharsets.UTF_8)
        );

        service.prepareGitCleanView(run, projectRoot);

        Assertions.assertEquals(
                "tracked-skill\n",
                Files.readString(projectRoot.resolve(".qwen/skills/project-analysis/SKILL.md"), StandardCharsets.UTF_8)
        );
        Assertions.assertEquals("", gitOutput(projectRoot, "status", "--porcelain", "--", ".qwen"));
    }

    @Test
    void prepareGitCleanViewIgnoresDirtyMarkdownRulesUnderProjectOnlyPolicy() throws Exception {
        Path projectRoot = initGitRepo("project-only-md");
        Files.createDirectories(projectRoot.resolve(".claude"));
        Files.writeString(projectRoot.resolve(".claude/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("CLAUDE.md"), "project rules\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("claude", "project_only");
        RunEntity run = runForAgent("claude");
        // project_only leaves CLAUDE.md in place — it is not quarantined.
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "project_only");

        // The agent legitimately edits the project-owned markdown rules in place.
        Files.writeString(projectRoot.resolve("CLAUDE.md"), "project rules edited by agent\n", StandardCharsets.UTF_8);

        // Must not throw: the dirty markdown was intentionally left untouched by the policy.
        Assertions.assertDoesNotThrow(() -> service.prepareGitCleanView(run, projectRoot));
    }

    @Test
    void restoreClearsManagedRuntimeRulesExcludeBlockAndKeepsUserEntries() throws Exception {
        Path projectRoot = initGitRepo("exclude-cleanup");
        Files.writeString(projectRoot.resolve("QWEN.md"), "project rules\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        RunEntity run = runForAgent("qwen");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "flow_only");

        // Simulate what materializeWorkspace writes for rules_source=flow: a managed exclude
        // block for the runtime rules file, next to a pre-existing user entry.
        Path excludePath = projectRoot.resolve(".git/info/exclude");
        Files.createDirectories(excludePath.getParent());
        Files.writeString(
                excludePath,
                "user-entry.txt\n"
                        + "# >>> hgsdlc runtime rules (auto-managed, removed on project-view restore) >>>\n"
                        + "QWEN.md\n"
                        + "# <<< hgsdlc runtime rules <<<\n",
                StandardCharsets.UTF_8
        );

        service.restoreForPublish(run, projectRoot);

        String exclude = Files.readString(excludePath, StandardCharsets.UTF_8);
        Assertions.assertFalse(exclude.contains("hgsdlc runtime rules"), exclude);
        Assertions.assertFalse(exclude.contains("QWEN.md"), exclude);
        Assertions.assertTrue(exclude.contains("user-entry.txt"), exclude);
    }

    @Test
    void quarantineRollsBackMovedFilesWhenManifestWriteFails() throws Exception {
        Path projectRoot = tempDir.resolve("manifest-write-fails");
        Files.createDirectories(projectRoot);
        Files.writeString(projectRoot.resolve("QWEN.md"), "original QWEN.md", StandardCharsets.UTF_8);

        WorkspacePort failingManifestWrite = Mockito.spy(new DefaultWorkspaceAdapter());
        Mockito.doThrow(new IOException("disk full"))
                .when(failingManifestWrite)
                .writeString(
                        Mockito.argThat(p -> p != null && p.toString().endsWith("quarantine.json")),
                        Mockito.anyString(),
                        Mockito.any(Charset.class)
                );

        AgentWorkspaceQuarantineService service =
                serviceWithRuntimeAgent("qwen", "flow_only", failingManifestWrite);

        Assertions.assertThrows(
                ValidationException.class,
                () -> service.quarantineCurrentAgentWorkspace(runForAgent("qwen"), projectRoot, "flow_only")
        );

        // The file was physically moved into quarantine, but the manifest write failed.
        // Rollback must return it to the project so it is not orphaned (restore relies on the manifest).
        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertEquals(
                "original QWEN.md",
                Files.readString(projectRoot.resolve("QWEN.md"), StandardCharsets.UTF_8)
        );
        Assertions.assertFalse(Files.exists(projectRoot.resolve(".hgsdlc/quarantine/original/QWEN.md")));
    }

    @Test
    void quarantineRollbackRestoresTrackedFilesIntoGitIndexWhenManifestWriteFails() throws Exception {
        Path projectRoot = initGitRepo("manifest-write-fails-tracked");
        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("QWEN.md"), "tracked QWEN.md\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        WorkspacePort failingManifestWrite = Mockito.spy(new DefaultWorkspaceAdapter());
        Mockito.doThrow(new IOException("disk full"))
                .when(failingManifestWrite)
                .writeString(
                        Mockito.argThat(p -> p != null && p.toString().endsWith("quarantine.json")),
                        Mockito.anyString(),
                        Mockito.any(Charset.class)
                );

        AgentWorkspaceQuarantineService service =
                serviceWithRuntimeAgent("qwen", "flow_only", failingManifestWrite);

        Assertions.assertThrows(
                ValidationException.class,
                () -> service.quarantineCurrentAgentWorkspace(runForAgent("qwen"), projectRoot, "flow_only")
        );

        Assertions.assertTrue(Files.exists(projectRoot.resolve(".qwen/settings.json")));
        Assertions.assertEquals(
                "{\"mode\":\"project\"}\n",
                Files.readString(projectRoot.resolve(".qwen/settings.json"), StandardCharsets.UTF_8)
        );
        Assertions.assertEquals("", gitOutput(projectRoot, "status", "--porcelain"));
    }

    @Test
    void bestEffortRestoreContinuesAfterMissingQuarantineSource() throws Exception {
        Path projectRoot = initGitRepo("best-effort-missing-source");
        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("QWEN.md"), "original-qwen-md\n", StandardCharsets.UTF_8);
        git(projectRoot, "add", ".");
        git(projectRoot, "commit", "-m", "seed");

        AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
        RunEntity run = runForAgent("qwen");
        service.quarantineCurrentAgentWorkspace(run, projectRoot, "flow_only");

        // Simulate a lost quarantine source for .qwen while a runtime .qwen exists at the project path.
        // Processed first (insertion order), this entry hits the "runtime path exists but source missing" branch.
        deleteRecursively(projectRoot.resolve(".hgsdlc/quarantine/original/.qwen"));
        Files.createDirectories(projectRoot.resolve(".qwen"));
        Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"mode\":\"runtime\"}\n", StandardCharsets.UTF_8);

        // Best-effort restore must not abort on the first error: the later QWEN.md entry has to be restored.
        service.restoreBestEffort(run, projectRoot);

        Assertions.assertEquals(
                "original-qwen-md\n",
                Files.readString(projectRoot.resolve("QWEN.md"), StandardCharsets.UTF_8)
        );
    }

    private AgentWorkspaceQuarantineService serviceWithRuntimeAgent(String runtimeAgent) {
        return serviceWithRuntimeAgent(runtimeAgent, "flow_only");
    }

    private AgentWorkspaceQuarantineService serviceWithRuntimeAgent(String runtimeAgent, String rulesPolicy) {
        return serviceWithRuntimeAgent(runtimeAgent, rulesPolicy, new DefaultWorkspaceAdapter());
    }

    private AgentWorkspaceQuarantineService serviceWithRuntimeAgent(
            String runtimeAgent,
            String rulesPolicy,
            WorkspacePort workspacePort
    ) {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn(runtimeAgent);
        Mockito.when(settingsService.getRuntimeAgentRulesPolicy(Mockito.anyString())).thenReturn(rulesPolicy);
        return new AgentWorkspaceQuarantineService(workspacePort, new ObjectMapper(), settingsService);
    }

    private RunEntity runForAgent(String codingAgent) {
        String snapshot = "{\"coding_agent\":\"" + codingAgent + "\"}";
        return RunEntity.builder().flowSnapshotJson(snapshot).build();
    }

    private RunEntity runForAgentWithRules(String codingAgent, boolean hasRules) {
        String snapshot = hasRules
                ? "{\"coding_agent\":\"" + codingAgent + "\",\"rule_refs\":[\"rule.alpha\"]}"
                : "{\"coding_agent\":\"" + codingAgent + "\",\"rule_refs\":[]}";
        return RunEntity.builder().flowSnapshotJson(snapshot).build();
    }

    private void createAgentFiles(Path projectRoot, String agentDirName, String agentMarkdownName) throws Exception {
        Path agentDir = projectRoot.resolve("." + agentDirName);
        Files.createDirectories(agentDir);
        Files.writeString(agentDir.resolve("original.txt"), "original " + agentDirName, StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve(agentMarkdownName), "original " + agentMarkdownName, StandardCharsets.UTF_8);
        Files.writeString(projectRoot.resolve("AGENT.md"), "shared agent", StandardCharsets.UTF_8);
    }

    private void deleteRecursively(Path path) throws Exception {
        if (!Files.exists(path)) {
            return;
        }
        if (Files.isDirectory(path)) {
            try (var stream = Files.walk(path)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach((candidate) -> {
                    try {
                        Files.deleteIfExists(candidate);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                });
            }
            return;
        }
        Files.deleteIfExists(path);
    }

    private Path initGitRepo(String name) throws Exception {
        Path repo = tempDir.resolve(name);
        Files.createDirectories(repo);
        git(repo, "init");
        git(repo, "config", "user.name", "Tester");
        git(repo, "config", "user.email", "tester@example.com");
        return repo;
    }

    private void git(Path repo, String... args) throws Exception {
        Process process = new ProcessBuilder(command(args))
                .directory(repo.toFile())
                .redirectErrorStream(true)
                .start();
        int exitCode = process.waitFor();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (exitCode != 0) {
            throw new IOException("git command failed: " + output);
        }
    }

    private String gitOutput(Path repo, String... args) throws Exception {
        Process process = new ProcessBuilder(command(args))
                .directory(repo.toFile())
                .redirectErrorStream(true)
                .start();
        int exitCode = process.waitFor();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (exitCode != 0) {
            throw new IOException("git command failed: " + output);
        }
        return output;
    }

    private java.util.List<String> command(String... args) {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(java.util.List.of(args));
        return command;
    }
}
