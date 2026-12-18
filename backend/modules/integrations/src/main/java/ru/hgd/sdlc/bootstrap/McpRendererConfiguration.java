package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.ClaudeMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.CodexMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.GigacodeMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.QwenMcpConfigRenderer;

@Import({
        ClaudeMcpConfigRenderer.class,
        CodexMcpConfigRenderer.class,
        GigacodeMcpConfigRenderer.class,
        QwenMcpConfigRenderer.class
})
public class McpRendererConfiguration {
}
