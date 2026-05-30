package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class AgentTemplateLoaderTest {

    @Test
    void claudeStreamJsonLaunchCommandEnablesVerboseOutput() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "claude --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
                loader.defaultAgentLaunchCommand("claude")
        );
    }
}
