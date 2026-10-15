package ru.hgd.sdlc.application.execution.mcp;

import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.McpFormat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface AgentMcpConfigRenderer {
    McpFormat format();

    RenderedMcpConfig render(RenderRequest request);

    record RenderRequest(
            String codingAgent,
            Path projectRoot,
            Path configRoot,
            Map<String, McpRunSnapshot.Setting> settings,
            List<String> selectedRefs,
            Path configPath,
            List<String> cliArgs
    ) {
        public RenderRequest {
            configRoot = configRoot == null ? projectRoot : configRoot;
            settings = settings == null ? Map.of() : Map.copyOf(settings);
            selectedRefs = selectedRefs == null ? List.of() : List.copyOf(selectedRefs);
            cliArgs = cliArgs == null ? List.of() : List.copyOf(cliArgs);
        }
    }
}
