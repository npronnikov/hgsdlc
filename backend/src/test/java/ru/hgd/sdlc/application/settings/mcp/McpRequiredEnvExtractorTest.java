package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.util.List;

class McpRequiredEnvExtractorTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final McpRequiredEnvExtractor extractor = new McpRequiredEnvExtractor();

    @Test
    void stdioConfigDerivesRequiredEnvVarsWithoutValues() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "command": "npx",
                  "args": ["-y", "@modelcontextprotocol/server-github"],
                  "cwd": "${PROJECT_ROOT}",
                  "env_vars": ["GITHUB_TOKEN"],
                  "env": { "LOG_LEVEL": "info" }
                }
                """);

        Assertions.assertEquals(List.of("GITHUB_TOKEN"), extractor.extract(McpTransport.STDIO, config));
    }

    @Test
    void httpConfigDerivesBearerAndHeaderEnvVarsInOrder() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "url": "https://mcp.example.test/mcp",
                  "bearer_token_env_var": "MCP_API_TOKEN",
                  "static_headers": { "X-Region": "eu" },
                  "env_headers": { "X-Tenant": "MCP_TENANT", "X-Token": "MCP_API_TOKEN" }
                }
                """);

        Assertions.assertEquals(List.of("MCP_API_TOKEN", "MCP_TENANT"), extractor.extract(McpTransport.HTTP, config));
    }
}
