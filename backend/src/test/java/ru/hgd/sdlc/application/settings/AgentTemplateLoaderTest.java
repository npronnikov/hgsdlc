package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class AgentTemplateLoaderTest {

    @Test
    void claudeStreamJsonLaunchCommandEnablesVerboseOutput() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                loader.defaultAgentLaunchCommand("claude")
        );
    }

    @Test
    void codexLaunchCommandUsesModelPlaceholderViaEnvVar() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "CODEX_MODEL={{MODEL}} codex exec --yolo --json {{PROMPT}}",
                loader.defaultAgentLaunchCommand("codex")
        );
    }

    @Test
    void gigacodeLaunchCommandUsesModelPlaceholder() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "gigacode --model {{MODEL}} -p {{PROMPT}} --approval-mode auto-edit --output-format stream-json --include-partial-messages",
                loader.defaultAgentLaunchCommand("gigacode")
        );
    }
}
