package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

@Component
public class McpRequiredEnvExtractor {
    public List<String> extract(McpTransport transport, JsonNode config) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (transport == null || config == null || !config.isObject()) {
            return List.of();
        }
        if (transport == McpTransport.STDIO) {
            JsonNode envVars = config.get("env_vars");
            if (envVars != null && envVars.isArray()) {
                envVars.forEach(node -> addName(names, node.asText()));
            }
        }
        if (transport == McpTransport.HTTP) {
            addName(names, text(config.get("bearer_token_env_var")));
            JsonNode envHeaders = config.get("env_headers");
            if (envHeaders != null && envHeaders.isObject()) {
                envHeaders.fields().forEachRemaining(entry -> addName(names, entry.getValue().asText()));
            }
        }
        return new ArrayList<>(names);
    }

    private void addName(LinkedHashSet<String> names, String value) {
        String trimmed = value == null ? "" : value.trim();
        if (!trimmed.isEmpty()) {
            names.add(trimmed);
        }
    }

    private String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }
}
