package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class SubagentFileTargetTest {

    @Test
    void claudeSubagentsUseMarkdownDefinitions() {
        Assertions.assertEquals("reviewer.md", SubagentFileTarget.fileNameFor("claude", "reviewer"));
    }

    @Test
    void codexSubagentsKeepTomlDefinitions() {
        Assertions.assertEquals("reviewer.toml", SubagentFileTarget.fileNameFor("codex", "reviewer"));
    }
}
