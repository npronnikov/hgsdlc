package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class AgentTemplateLoaderTest {

    @Test
    void claudeLaunchCommandStartsAcpServer() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "npx -y @agentclientprotocol/claude-agent-acp",
                loader.defaultAgentLaunchCommand("claude")
        );
    }

    @Test
    void codexLaunchCommandStartsAcpServer() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "npx -y @agentclientprotocol/codex-acp",
                loader.defaultAgentLaunchCommand("codex")
        );
    }

    @Test
    void gigacodeLaunchCommandStartsNativeAcpServer() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "gigacode --acp",
                loader.defaultAgentLaunchCommand("gigacode")
        );
    }

    @Test
    void qwenLaunchCommandStartsNativeAcpServer() {
        AgentTemplateLoader loader = new AgentTemplateLoader();

        Assertions.assertEquals(
                "qwen --acp",
                loader.defaultAgentLaunchCommand("qwen")
        );
    }
}
