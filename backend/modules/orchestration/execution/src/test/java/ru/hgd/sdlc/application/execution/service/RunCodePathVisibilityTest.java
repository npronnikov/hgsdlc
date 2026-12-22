package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class RunCodePathVisibilityTest {

    @Test
    void hidesRunLocalAgentOutputAndKeepsWorkspaceSettingsVisible() {
        for (String path : java.util.List.of(".qwen/runtime", ".gigacode/runtime/projects/session.jsonl",
                ".claude-profile", ".claude-profile/.credentials.json", ".codex-home/auth.json")) {
            Assertions.assertTrue(RunCodePathVisibility.isHiddenWorkspacePath(path), path);
        }
        Assertions.assertFalse(RunCodePathVisibility.isHiddenWorkspacePath(".qwen/settings.json"));
        Assertions.assertFalse(RunCodePathVisibility.isHiddenWorkspacePath("main/.qwen/runtime/source.txt"));
        Assertions.assertFalse(RunCodePathVisibility.isHidden(".qwen/runtime/source.txt"));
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
