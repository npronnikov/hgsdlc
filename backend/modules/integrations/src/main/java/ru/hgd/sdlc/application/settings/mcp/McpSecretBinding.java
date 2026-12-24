package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.util.ArrayList;
import java.util.List;

/** Secret references keyed by their position in the MCP form. */
record McpSecretBinding(String key, ObjectNode value) {
    static void removeInactiveToken(JsonNode config) {
        var connection = config.path("connection");
        if (connection.path("auth") instanceof ObjectNode auth && !usesBearer(connection)) {
            auth.remove("token");
        }
    }

    private static boolean usesBearer(JsonNode connection) {
        return "REMOTE_ENDPOINT".equalsIgnoreCase(connection.path("type").asText().trim())
                && "BEARER".equalsIgnoreCase(connection.at("/auth/type").asText().trim());
    }

    static List<McpSecretBinding> from(JsonNode config) {
        List<McpSecretBinding> bindings = new ArrayList<>();
        addEntries(bindings, config.path("environment"), "env:");
        var connection = config.path("connection");
        if (usesBearer(connection)) {
            addSecret(bindings, "auth:bearer", connection.at("/auth/token"));
        }
        addEntries(bindings, config.path("headers"), "header:");
        return bindings;
    }

    private static void addEntries(List<McpSecretBinding> bindings, JsonNode entries, String prefix) {
        if (!entries.isArray()) return;
        for (var entry : entries) {
            addSecret(bindings, prefix + entry.path("name").asText().trim(), entry.path("value"));
        }
    }

    private static void addSecret(List<McpSecretBinding> bindings, String key, JsonNode value) {
        if (value instanceof ObjectNode object && "SECRET".equalsIgnoreCase(object.path("kind").asText().trim())) {
            bindings.add(new McpSecretBinding(key, object));
        }
    }

    boolean appliesTo(McpTransport transport) {
        return key.startsWith("env:") ? transport == McpTransport.STDIO : transport == McpTransport.HTTP;
    }

    String secretId() {
        return value.path("secret_id").asText("");
    }
}
