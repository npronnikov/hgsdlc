package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.AllowedJsonMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.StrictJsonMcpConfigRenderer;
import ru.hgd.sdlc.adapters.plugin.agent.mcp.TomlMcpConfigRenderer;
import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class McpServerPreviewServiceTest {
    @ParameterizedTest
    @CsvSource({
            "toml,.custom/mcp.config,toml",
            "strict-json,.custom/mcp.toml,json",
            "allowed-json,.custom/mcp.data,json"
    })
    void previewUsesConfiguredFormatRegardlessOfFileExtension(String profile, String path, String format) throws Exception {
        var agents = AgentTemplateLoaderTestSupport.fromApplicationConfig(Map.of(
                "runtime.agent-descriptors.custom.label", "Custom",
                "runtime.agent-descriptors.custom.launch-command", "custom --acp",
                "runtime.agent-descriptors.custom.mcp.format", profile,
                "runtime.agent-descriptors.custom.mcp.path", path));
        var mapper = new ObjectMapper();
        var service = new McpServerPreviewService(new McpSettingsNormalizer(), new McpSettingsValidator(), mapper,
                List.of(new AllowedJsonMcpConfigRenderer(), new StrictJsonMcpConfigRenderer(), new TomlMcpConfigRenderer()), agents);

        var preview = service.render(new RenderMcpServerPreviewCommand("custom", "tools",
                mapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"fixture-mcp\"}}")));

        assertEquals(format, preview.format());
        assertEquals(path, preview.path());
        if (format.equals("toml")) {
            assertTrue(preview.content().contains("[mcp_servers.tools]"));
        } else {
            assertEquals("fixture-mcp", mapper.readTree(preview.content())
                    .path("mcpServers").path("tools").path("command").asText());
        }
    }
}
