package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.domain.shared.ValidationException;

/** Shared by Runtime Settings and the worker, including settings saved before the upgrade. */
public final class CodexRuntimeSettings {
    private static final ObjectReader READER = new ObjectMapper().readerFor(ObjectNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private CodexRuntimeSettings() {}

    public static String normalize(String json) {
        if (json == null || json.isBlank()) return "{}";
        ObjectNode config;
        try {
            config = READER.readValue(json);
        } catch (JsonProcessingException ex) {
            // Parser diagnostics may contain credentials.
            throw new ValidationException("Codex Runtime settings must be a JSON object");
        }
        if (config == null) throw new ValidationException("Codex Runtime settings must be a JSON object");
        if (config.has("approval") || config.has("context") || config.has("env")) {
            throw new ValidationException(
                    "Use native Codex settings: model, approval_policy, sandbox_mode, project_doc_fallback_filenames");
        }
        if (config.has("mcp_servers") || config.properties().stream().anyMatch(e -> e.getKey().startsWith("mcp_servers."))) {
            throw new ValidationException("Configure Codex MCP servers through node bindings");
        }
        return config.toString();
    }
}
