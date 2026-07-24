package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
public class CodexMcpConfigRenderer implements AgentMcpConfigRenderer {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public boolean supportsAgent(String codingAgent) {
        return "codex".equalsIgnoreCase(codingAgent == null ? "" : codingAgent.trim());
    }

    @Override
    public RenderedMcpConfig render(RenderRequest request) {
        StringBuilder toml = new StringBuilder();
        toml.append("[features]\n");
        toml.append("multi_agent = true\n");
        for (String ref : request.selectedRefs()) {
            McpRunSnapshot.Setting setting = request.settings().get(ref);
            if (setting == null) {
                continue;
            }
            toml.append("\n[mcp_servers.").append(ref).append("]\n");
            if (setting.transport() == McpTransport.HTTP) {
                appendHttpServer(toml, ref, setting);
                continue;
            }
            toml.append("command = \"").append(escape(setting.config().path("command").asText())).append("\"\n");
            if (setting.config().has("args") && setting.config().get("args").isArray()) {
                toml.append("args = [");
                for (int i = 0; i < setting.config().get("args").size(); i++) {
                    if (i > 0) {
                        toml.append(", ");
                    }
                    toml.append("\"").append(escape(setting.config().get("args").get(i).asText())).append("\"");
                }
                toml.append("]\n");
            }
            if (setting.config().has("cwd")) {
                toml.append("cwd = \"")
                        .append(escape(resolveProjectRootPlaceholder(setting.config().get("cwd").asText(), request.projectRoot())))
                        .append("\"\n");
            }
            ObjectNode env = AgentMcpJson.stdioEnv(objectMapper, setting);
            appendTomlTable(toml, "mcp_servers." + ref + ".env", env);
        }
        Path configPath = Path.of(".codex-home/config.toml");
        return new RenderedMcpConfig(
                Map.of(configPath, toml.toString()),
                List.of(),
                Map.of("mcp_config_path", configPath.toString(), "mcp_refs", request.selectedRefs())
        );
    }

    private String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String resolveProjectRootPlaceholder(String value, Path projectRoot) {
        if (value == null) {
            return "";
        }
        return value.replace("${PROJECT_ROOT}", projectRoot.toAbsolutePath().normalize().toString());
    }

    private void appendHttpServer(StringBuilder toml, String ref, McpRunSnapshot.Setting setting) {
        toml.append("url = \"").append(escape(setting.config().path("url").asText())).append("\"\n");
        String bearerTokenEnv = text(setting.config().get("bearer_token_env_var"));
        if (bearerTokenEnv != null) {
            toml.append("bearer_token_env_var = \"").append(escape(bearerTokenEnv)).append("\"\n");
        }
        appendInlineTomlMap(toml, "http_headers", setting.config().get("static_headers"));
        appendInlineTomlMap(toml, "env_http_headers", setting.config().get("env_headers"));
    }

    private void appendTomlTable(StringBuilder toml, String tableName, ObjectNode values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        toml.append("\n[").append(tableName).append("]\n");
        values.fields().forEachRemaining(entry ->
                toml.append("\"")
                        .append(escape(entry.getKey()))
                        .append("\"")
                        .append(" = \"")
                        .append(escape(entry.getValue().asText()))
                        .append("\"\n")
        );
    }

    private String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private void appendInlineTomlMap(StringBuilder toml, String fieldName, JsonNode values) {
        if (values == null || !values.isObject() || values.isEmpty()) {
            return;
        }
        toml.append(fieldName).append(" = { ");
        final boolean[] first = {true};
        values.fields().forEachRemaining(entry -> {
            if (!first[0]) {
                toml.append(", ");
            }
            first[0] = false;
            toml.append("\"")
                    .append(escape(entry.getKey()))
                    .append("\" = \"")
                    .append(escape(entry.getValue().asText()))
                    .append("\"");
        });
        toml.append(" }\n");
    }
}
