package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.shared.ValidationException;

final class AgentMcpJson {
    private AgentMcpJson() {
    }

    static ObjectNode toClaudeServer(ObjectMapper objectMapper, McpRunSnapshot.Setting setting) {
        ObjectNode server = objectMapper.createObjectNode();
        server.put("command", setting.config().path("command").asText());
        if (setting.config().has("args")) {
            server.set("args", setting.config().get("args"));
        }
        if (setting.config().has("cwd")) {
            server.set("cwd", setting.config().get("cwd"));
        }
        ObjectNode env = objectMapper.createObjectNode();
        for (String name : setting.requiredEnv()) {
            env.put(name, "${" + name + "}");
        }
        if (setting.config().has("env") && setting.config().get("env").isObject()) {
            setting.config().get("env").fields().forEachRemaining(entry -> env.set(entry.getKey(), entry.getValue()));
        }
        if (!env.isEmpty()) {
            server.set("env", env);
        }
        return server;
    }

    static String write(ObjectMapper objectMapper, ObjectNode root) {
        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to render MCP JSON");
        }
    }
}
