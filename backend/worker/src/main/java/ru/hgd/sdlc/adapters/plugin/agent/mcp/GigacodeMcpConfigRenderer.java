package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import org.springframework.stereotype.Component;

import java.nio.file.Path;

@Component
public class GigacodeMcpConfigRenderer extends QwenCompatibleMcpConfigRenderer {
    @Override
    public boolean supportsAgent(String codingAgent) {
        return "gigacode".equalsIgnoreCase(codingAgent == null ? "" : codingAgent.trim());
    }

    @Override
    protected Path settingsPath() {
        return Path.of(".gigacode/settings.json");
    }
}
