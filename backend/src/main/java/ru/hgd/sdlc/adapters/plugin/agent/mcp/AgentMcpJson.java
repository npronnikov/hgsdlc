package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

final class AgentMcpJson {
    private AgentMcpJson() {
    }

    static ObjectNode toClaudeServer(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        ObjectNode server = objectMapper.createObjectNode();
        if (setting.transport() == McpTransport.HTTP) {
            server.put("url", setting.config().path("url").asText());
            ObjectNode headers = httpHeaders(objectMapper, setting.config());
            if (!headers.isEmpty()) {
                server.set("headers", headers);
            }
            return server;
        }
        server.put("command", setting.config().path("command").asText());
        if (setting.config().has("args")) {
            server.set("args", setting.config().get("args"));
        }
        if (setting.config().has("cwd")) {
            server.set("cwd", setting.config().get("cwd"));
        }
        ObjectNode env = stdioEnv(objectMapper, setting);
        if (!env.isEmpty()) {
            server.set("env", env);
        }
        return server;
    }

    static ObjectNode toQwenServer(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        if (setting.transport() != McpTransport.HTTP) {
            return toClaudeServer(objectMapper, setting);
        }
        ObjectNode server = objectMapper.createObjectNode();
        server.put("httpUrl", setting.config().path("url").asText());
        ObjectNode headers = httpHeaders(objectMapper, setting.config());
        if (!headers.isEmpty()) {
            server.set("headers", headers);
        }
        return server;
    }

    static ObjectNode stdioEnv(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        ObjectNode env = objectMapper.createObjectNode();
        for (String name : setting.requiredEnv()) {
            env.put(name, "${" + name + "}");
        }
        if (setting.config().has("env") && setting.config().get("env").isObject()) {
            setting.config().get("env").fields().forEachRemaining(entry -> env.set(entry.getKey(), entry.getValue()));
        }
        return env;
    }

    static ObjectNode httpHeaders(ObjectMapper objectMapper, JsonNode config) {
        ObjectNode headers = objectMapper.createObjectNode();
        String bearerTokenEnv = text(config.get("bearer_token_env_var"));
        if (bearerTokenEnv != null) {
            headers.put("Authorization", "Bearer ${" + bearerTokenEnv + "}");
        }
        JsonNode staticHeaders = config.get("static_headers");
        if (staticHeaders != null && staticHeaders.isObject()) {
            staticHeaders.fields().forEachRemaining(entry -> headers.set(entry.getKey(), entry.getValue()));
        }
        JsonNode envHeaders = config.get("env_headers");
        if (envHeaders != null && envHeaders.isObject()) {
            envHeaders.fields().forEachRemaining(entry -> headers.put(entry.getKey(), "${" + entry.getValue().asText() + "}"));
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

    private static String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }
}
