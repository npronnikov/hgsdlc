package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class CodexMcpConfigRendererTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CodexMcpConfigRenderer renderer = new CodexMcpConfigRenderer();

    @Test
    void codexTomlContainsOnlySelectedServers() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                Path.of("/tmp/project"),
                Path.of("/tmp/project"),
                Map.of(
                        "github", setting("npx"),
                        "docs", setting("docs-mcp")
                ),
                List.of("github")
        ));

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("[mcp_servers.github]"));
        Assertions.assertTrue(toml.contains("command = \"npx\""));
        Assertions.assertFalse(toml.contains("docs"));
        Assertions.assertTrue(rendered.additionalCliArgs().isEmpty());
    }

    @Test
    void codexTomlResolvesProjectRootPlaceholderInCwd() throws Exception {
        RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
                "codex",
                Path.of("/tmp/project"),
                Path.of("/tmp/run"),
                Map.of("github", setting("npx", "${PROJECT_ROOT}/tools")),
                List.of("github")
        ));

        String toml = rendered.filesToWrite().get(Path.of(".codex-home/config.toml"));
        Assertions.assertTrue(toml.contains("cwd = \"/tmp/project/tools\""));
        Assertions.assertFalse(toml.contains("${PROJECT_ROOT}"));
    }

    private McpRunSnapshot.Setting setting(String command) throws Exception {
        return setting(command, null);
    }

    private McpRunSnapshot.Setting setting(String command, String cwd) throws Exception {
        String cwdJson = cwd == null ? "" : ",\"cwd\":\"" + cwd + "\"";
        return new McpRunSnapshot.Setting(
                McpTransport.STDIO,
                objectMapper.readTree("{\"command\":\"" + command + "\",\"args\":[\"-y\"],\"env_vars\":[\"TOKEN\"]" + cwdJson + "}"),
                List.of("TOKEN")
        );
    }
}
