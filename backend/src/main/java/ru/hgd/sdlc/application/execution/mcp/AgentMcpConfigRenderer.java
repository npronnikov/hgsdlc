package ru.hgd.sdlc.application.execution.mcp;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface AgentMcpConfigRenderer {
    boolean supportsAgent(String codingAgent);

    RenderedMcpConfig render(RenderRequest request);

    record RenderRequest(
            String codingAgent,
            Path projectRoot,
            Path configRoot,
            Map<String, McpRunSnapshot.Setting> settings,
            List<String> selectedRefs
    ) {
        public RenderRequest {
            configRoot = configRoot == null ? projectRoot : configRoot;
            settings = settings == null ? Map.of() : Map.copyOf(settings);
            selectedRefs = selectedRefs == null ? List.of() : List.copyOf(selectedRefs);
        }
    }
}
