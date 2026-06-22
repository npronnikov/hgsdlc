package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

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
        service.registerRuntimeOwnedPaths(run, projectRoot, "qwen");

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

    private AgentWorkspaceQuarantineService serviceWithRuntimeAgent(String runtimeAgent) {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn(runtimeAgent);
        Mockito.when(settingsService.getRuntimeAgentRulesPolicy(Mockito.anyString())).thenReturn("flow_only");
        return new AgentWorkspaceQuarantineService(new DefaultWorkspaceAdapter(), new ObjectMapper(), settingsService);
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
}
