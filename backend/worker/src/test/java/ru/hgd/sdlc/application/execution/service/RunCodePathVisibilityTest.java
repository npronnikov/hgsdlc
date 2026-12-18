package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;

import java.nio.file.Files;
import java.nio.file.Path;

class RunCodePathVisibilityTest {

    @Test
    void hidesRunLocalAgentOutputAndKeepsWorkspaceSettingsVisible() {
        for (String path : java.util.List.of(".qwen/runtime", ".gigacode/runtime/projects/session.jsonl",
                ".claude-profile", ".claude-profile/.credentials.json", ".codex-home/auth.json",
                ".opencode-run/opencode.db", ".opencode-run/opencode.db-wal", ".opencode-run/opencode.db-shm",
                ".opencode-shared-" + "0".repeat(64))) {
            Assertions.assertTrue(RunCodePathVisibility.isHiddenWorkspacePath(path), path);
        }
        Assertions.assertFalse(RunCodePathVisibility.isHiddenWorkspacePath("repo/.opencode-run/file.txt"));
        Assertions.assertFalse(RunCodePathVisibility.isHiddenWorkspacePath("opencode.json"));
        Assertions.assertFalse(RunCodePathVisibility.isHiddenWorkspacePath(".qwen/settings.json"));
        Assertions.assertFalse(RunCodePathVisibility.isHiddenWorkspacePath("main/.qwen/runtime/source.txt"));
        Assertions.assertFalse(RunCodePathVisibility.isHidden(".qwen/runtime/source.txt"));
    }

    @Test
    void resolvesLinksBeforeExposingFilesInRunCode(@TempDir Path root) throws Exception {
        var workspace = new DefaultWorkspaceAdapter();
        var privateDir = Files.createDirectory(root.resolve(".claude-profile"));
        var session = Files.createFile(privateDir.resolve("session.jsonl"));
        var alias = Files.createSymbolicLink(root.resolve("alias"), privateDir.getFileName());
        var document = Files.createFile(root.resolve("report.txt"));

        Assertions.assertTrue(RunCodePathVisibility.isHiddenTarget(workspace, root, alias.resolve(session.getFileName())));
        Assertions.assertFalse(RunCodePathVisibility.isHiddenTarget(workspace, root, document));
    }

    @Test
    void hidesUserCtxFilesUnderHgsdlc() {
        Assertions.assertTrue(RunCodePathVisibility.isHidden(".hgsdlc/user_ctx/spec.md"));
        Assertions.assertTrue(RunCodePathVisibility.isHidden(".hgsdlc/user_ctx/data.xlsx.csv"));
        Assertions.assertTrue(RunCodePathVisibility.isHidden(".hgsdlc/user_ctx/requirements.docx.txt"));
        Assertions.assertTrue(RunCodePathVisibility.isHidden(".hgsdlc/user_ctx/sub/dir/notes.txt"));
        Assertions.assertTrue(RunCodePathVisibility.isHidden("/ws/run-1/.hgsdlc/user_ctx/spec.md"));
        Assertions.assertTrue(RunCodePathVisibility.isHidden(".hgsdlc\\user_ctx\\spec.md"));
        Assertions.assertTrue(RunCodePathVisibility.isHidden(".hgsdlc/user_ctx"));
    }

    @Test
    void keepsNonUserCtxPathsVisible() {
        Assertions.assertFalse(RunCodePathVisibility.isHidden(".hgsdlc/nodes/review/attempt-1/report.md"));
        Assertions.assertFalse(RunCodePathVisibility.isHidden("src/main/App.java"));
        Assertions.assertFalse(RunCodePathVisibility.isHidden("user_ctx/spec.md"));
    }
}
