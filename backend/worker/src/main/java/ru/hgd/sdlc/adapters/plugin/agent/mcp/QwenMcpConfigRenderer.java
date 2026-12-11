package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import org.springframework.stereotype.Component;

import java.nio.file.Path;

@Component
public class QwenMcpConfigRenderer extends QwenCompatibleMcpConfigRenderer {
    @Override
    public boolean supportsAgent(String codingAgent) {
        return "qwen".equalsIgnoreCase(codingAgent == null ? "" : codingAgent.trim());
    }

    @Override
    protected Path settingsPath() {
        return Path.of(".qwen/settings.json");
    }
}
