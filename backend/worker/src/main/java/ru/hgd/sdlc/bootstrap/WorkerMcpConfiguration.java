package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSecretRepositoryImpl;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;

@Import({
        McpWorkspaceMaterializer.class,
        McpServerSecretRepositoryImpl.class,
        McpRendererConfiguration.class
})
public class WorkerMcpConfiguration {
}
