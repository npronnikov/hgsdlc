package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.function.UnaryOperator;

final class AgentMcpJson {
    private static final java.util.Set<String> CONNECTION_STANDARD_FIELDS = java.util.Set.of(
            "type", "command", "args", "cwd", "url", "auth"
    );

    private AgentMcpJson() {
    }

    static ObjectNode toClaudeServer(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        ObjectNode server = objectMapper.createObjectNode();
        if (setting.transport() == McpTransport.HTTP) {
            JsonNode connection = setting.config().path("connection");
            server.put("type", "http");
            server.put("url", connection.path("url").asText());
            appendCustomConnectionFields(server, connection);
            ObjectNode headers = httpHeaders(objectMapper, setting.config());
            if (!headers.isEmpty()) {
                server.set("headers", headers);
            }
            return server;
        }
        JsonNode connection = setting.config().path("connection");
        server.put("command", connection.path("command").asText());
        if (connection.has("args")) {
            server.set("args", connection.get("args"));
        }
        if (connection.has("cwd")) {
            server.set("cwd", connection.get("cwd"));
        }
        appendCustomConnectionFields(server, connection);
        ObjectNode env = stdioEnv(objectMapper, setting);
        if (!env.isEmpty()) {
            server.set("env", env);
        }
        return server;
    }

    static void appendCustomConnectionFields(ObjectNode server, JsonNode connection) {
        if (connection == null || !connection.isObject()) {
            return;
        }
        connection.fields().forEachRemaining(entry -> {
            if (!CONNECTION_STANDARD_FIELDS.contains(entry.getKey())) {
                server.set(entry.getKey(), entry.getValue());
            }
        });
    }

    static ObjectNode toQwenServer(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        if (setting.transport() != McpTransport.HTTP) {
            return toClaudeServer(objectMapper, setting);
        }
        ObjectNode server = objectMapper.createObjectNode();
        JsonNode connection = setting.config().path("connection");
        server.put("httpUrl", connection.path("url").asText());
        appendCustomConnectionFields(server, connection);
        ObjectNode headers = httpHeaders(objectMapper, setting.config());
        if (!headers.isEmpty()) {
            server.set("headers", headers);
        }
        return server;
    }

    static ObjectNode stdioEnv(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        ObjectNode env = objectMapper.createObjectNode();
        JsonNode environment = setting.config().get("environment");
        if (environment != null && environment.isArray()) {
            environment.forEach(entry -> {
                JsonNode value = entry.path("value");
                if ("PLAIN".equalsIgnoreCase(value.path("kind").asText()) && value.hasNonNull("value")) {
                    env.put(entry.path("name").asText(), value.path("value").asText());
                }
            });
        }
        return env;
    }

    static ObjectNode plainBearerHeaders(ObjectMapper objectMapper, JsonNode config) {
        ObjectNode headers = objectMapper.createObjectNode();
        JsonNode auth = config.at("/connection/auth");
        JsonNode token = auth.path("token");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText())
                && "PLAIN".equalsIgnoreCase(token.path("kind").asText()) && token.hasNonNull("value")) {
            headers.put("Authorization", "Bearer " + token.path("value").asText());
        }
        return headers;
    }

    static ObjectNode httpHeaders(ObjectMapper objectMapper, JsonNode config) {
        return httpHeaders(objectMapper, config, name -> "${" + name + "}");
    }

    static ObjectNode httpHeaders(ObjectMapper objectMapper, JsonNode config, UnaryOperator<String> envRef) {
        ObjectNode headers = plainBearerHeaders(objectMapper, config);
        JsonNode auth = config.path("connection").path("auth");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText()) && isSecret(auth.path("token"))) {
            headers.put("Authorization", "Bearer " + envRef.apply(McpEnvironmentNameUtil.bearerTokenName(
                    auth.path("token"),
                    config.path("server_name").asText()
            )));
        }
        JsonNode configHeaders = config.get("headers");
        if (configHeaders != null && configHeaders.isArray()) {
            configHeaders.forEach(entry -> {
                JsonNode value = entry.path("value");
                String headerName = entry.path("name").asText();
                if ("PLAIN".equalsIgnoreCase(value.path("kind").asText()) && value.hasNonNull("value")) {
                    headers.put(headerName, value.path("value").asText());
                } else if (isSecret(value)) {
                    headers.put(headerName, envRef.apply(McpEnvironmentNameUtil.headerSecretName(
                            value,
                            config.path("server_name").asText(),
                            headerName
                    )));
                }
            });
        }
        return headers;
    }

    static String write(ObjectMapper objectMapper, ObjectNode root) {
        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to render MCP JSON");
        }
    }

    private static boolean isSecret(JsonNode value) {
        return value != null && value.isObject() && "SECRET".equalsIgnoreCase(value.path("kind").asText());
    }
}
