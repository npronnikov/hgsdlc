package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;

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
            JsonNode connection = setting.config().path("connection");
            toml.append("command = \"").append(escape(connection.path("command").asText())).append("\"\n");
            if (connection.has("args") && connection.get("args").isArray()) {
                toml.append("args = [");
                for (int i = 0; i < connection.get("args").size(); i++) {
                    if (i > 0) {
                        toml.append(", ");
                    }
                    toml.append("\"").append(escape(connection.get("args").get(i).asText())).append("\"");
                }
                toml.append("]\n");
            }
            if (connection.has("cwd")) {
                toml.append("cwd = \"")
                        .append(escape(resolveProjectRootPlaceholder(connection.get("cwd").asText(), request.projectRoot())))
                        .append("\"\n");
            }
            appendCustomConnectionFields(toml, connection);
            appendStdioEnvironment(toml, ref, setting);
        }
        Path configPath = Path.of(".codex-home/config.toml");
        return new RenderedMcpConfig(
                Map.of(configPath, toml.toString()),
                List.of(),
                Map.of("mcp_config_path", LogicalPathUtil.toSlashString(configPath), "mcp_refs", request.selectedRefs())
        );
    }

    private void appendStdioEnvironment(StringBuilder toml, String ref, McpRunSnapshot.Setting setting) {
        var inherited = objectMapper.createArrayNode();
        for (var entry : setting.config().path("environment")) {
            if (isSecret(entry.path("value"))) inherited.add(entry.path("name").asText());
        }
        if (!inherited.isEmpty()) toml.append("env_vars = ").append(inherited).append("\n");
        appendTomlTable(toml, "mcp_servers." + ref + ".env", AgentMcpJson.stdioEnv(objectMapper, setting));
    }

    private String escape(String value) {
        String quoted = TextNode.valueOf(value == null ? "" : value).toString();
        return quoted.substring(1, quoted.length() - 1).replace("\u007F", "\\u007F");
    }

    private String resolveProjectRootPlaceholder(String value, Path projectRoot) {
        if (value == null) {
            return "";
        }
        return value.replace("${PROJECT_ROOT}", LogicalPathUtil.toSlashString(projectRoot.toAbsolutePath().normalize()));
    }

    private void appendHttpServer(StringBuilder toml, String ref, McpRunSnapshot.Setting setting) {
        JsonNode config = setting.config();
        toml.append("url = \"").append(escape(config.path("connection").path("url").asText())).append("\"\n");
        JsonNode auth = config.path("connection").path("auth");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText()) && isSecret(auth.path("token"))) {
            toml.append("bearer_token_env_var = \"")
                    .append(escape(McpEnvironmentNameUtil.bearerTokenName(
                            auth.path("token"),
                            config.path("server_name").asText()
                    )))
                    .append("\"\n");
        }
        appendCustomConnectionFields(toml, config.path("connection"));
        appendHeaderMap(toml, "http_headers", config, false);
        appendHeaderMap(toml, "env_http_headers", config, true);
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

    private void appendHeaderMap(StringBuilder toml, String fieldName, JsonNode config, boolean secretValues) {
        ObjectNode values = secretValues ? objectMapper.createObjectNode() : AgentMcpJson.plainBearerHeaders(objectMapper, config);
        JsonNode headers = config.get("headers");
        if (headers != null && headers.isArray()) {
            headers.forEach(entry -> {
                JsonNode value = entry.path("value");
                String headerName = entry.path("name").asText();
                if (!secretValues && "PLAIN".equalsIgnoreCase(value.path("kind").asText()) && value.hasNonNull("value")) {
                    values.put(headerName, value.path("value").asText());
                }
                if (secretValues && isSecret(value)) {
                    values.put(headerName, McpEnvironmentNameUtil.headerSecretName(
                            value,
                            config.path("server_name").asText(),
                            headerName
                    ));
                }
            });
        }
        appendInlineTomlMap(toml, fieldName, values);
    }

    private void appendCustomConnectionFields(StringBuilder toml, JsonNode connection) {
        connection.fields().forEachRemaining(entry -> {
            if (List.of("type", "command", "args", "cwd", "url", "auth").contains(entry.getKey())) {
                return;
            }
            JsonNode value = entry.getValue();
            if (value.isNumber() || value.isBoolean()) {
                toml.append("\"").append(escape(entry.getKey())).append("\" = ").append(value.asText()).append("\n");
            } else if (value.isTextual()) {
                toml.append("\"").append(escape(entry.getKey())).append("\" = \"").append(escape(value.asText())).append("\"\n");
            }
        });
    }

    private boolean isSecret(JsonNode value) {
        return value != null && value.isObject() && "SECRET".equalsIgnoreCase(value.path("kind").asText());
    }
}
