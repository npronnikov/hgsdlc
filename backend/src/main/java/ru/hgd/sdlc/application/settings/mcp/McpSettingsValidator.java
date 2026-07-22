package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class McpSettingsValidator {
    private static final Pattern CANONICAL_NAME = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> STDIO_FIELDS = Set.of("command", "args", "cwd", "env_vars", "env");
    private static final Set<String> HTTP_FIELDS = Set.of("url", "bearer_token_env_var", "static_headers", "env_headers");

    public void validate(String canonicalName, McpTransport transport, JsonNode config) {
        validateCanonicalName(canonicalName);
        if (transport == null) {
            throw new ValidationException("transport is required");
        }
        if (config == null || !config.isObject()) {
            throw new ValidationException("config must be an object");
        }
        if (transport == McpTransport.STDIO) {
            validateFields(config, STDIO_FIELDS);
            requireText(config, "command");
            validateStringArray(config, "args");
            validateStringArray(config, "env_vars");
            validateStringObject(config, "env");
            validateCwd(config.get("cwd"));
            return;
        }
        validateFields(config, HTTP_FIELDS);
        requireText(config, "url");
        validateEnvName(config.get("bearer_token_env_var"), "bearer_token_env_var", false);
        validateStringObject(config, "static_headers");
        validateStringObject(config, "env_headers");
        validateEnvHeaders(config.get("env_headers"));
    }

    private void validateCanonicalName(String canonicalName) {
        String normalized = canonicalName == null ? "" : canonicalName.trim().toLowerCase();
        if (!CANONICAL_NAME.matcher(normalized).matches()) {
            throw new ValidationException("canonical_name must match [a-z0-9][a-z0-9._-]*");
        }
    }

    private void validateFields(JsonNode config, Set<String> allowedFields) {
        Iterator<String> names = config.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowedFields.contains(name)) {
                throw new ValidationException("Unsupported MCP config field: " + name);
            }
        }
    }

    private void requireText(JsonNode config, String fieldName) {
        JsonNode node = config.get(fieldName);
        if (node == null || !node.isTextual() || node.asText().trim().isEmpty()) {
            throw new ValidationException(fieldName + " is required");
        }
    }

    private void validateStringArray(JsonNode config, String fieldName) {
        JsonNode node = config.get(fieldName);
        if (node == null || node.isNull()) {
            return;
        }
        if (!node.isArray()) {
            throw new ValidationException(fieldName + " must be an array");
        }
        node.forEach(item -> {
            if (!item.isTextual()) {
                throw new ValidationException(fieldName + " entries must be strings");
            }
        });
        if ("env_vars".equals(fieldName)) {
            node.forEach(item -> validateEnvName(item, fieldName, true));
        }
    }

    private void validateStringObject(JsonNode config, String fieldName) {
        JsonNode node = config.get(fieldName);
        if (node == null || node.isNull()) {
            return;
        }
        if (!node.isObject()) {
            throw new ValidationException(fieldName + " must be an object");
        }
        node.fields().forEachRemaining(entry -> {
            if (!entry.getValue().isTextual()) {
                throw new ValidationException(fieldName + " values must be strings");
            }
        });
    }

    private void validateEnvHeaders(JsonNode node) {
        if (node == null || node.isNull()) {
            return;
        }
        node.fields().forEachRemaining(entry -> validateEnvName(entry.getValue(), "env_headers." + entry.getKey(), true));
    }

    private void validateEnvName(JsonNode node, String fieldName, boolean required) {
        if (node == null || node.isNull()) {
            if (required) {
                throw new ValidationException(fieldName + " is required");
            }
            return;
        }
        if (!node.isTextual()) {
            throw new ValidationException(fieldName + " must be a string");
        }
        String value = node.asText().trim();
        if (value.isEmpty() && !required) {
            return;
        }
        if (!ENV_NAME.matcher(value).matches()) {
            throw new ValidationException(fieldName + " must be an environment variable name");
        }
    }

    private void validateCwd(JsonNode cwd) {
        if (cwd == null || cwd.isNull()) {
            return;
        }
        if (!cwd.isTextual()) {
            throw new ValidationException("cwd must be a string");
        }
        String value = cwd.asText().trim();
        if (value.contains("${") && !value.startsWith("${PROJECT_ROOT}")) {
            throw new ValidationException("cwd supports only ${PROJECT_ROOT} placeholder");
        }
        String resolved = value.replace("${PROJECT_ROOT}", "/project");
        Path normalized = Path.of(resolved).normalize();
        if (normalized.toString().contains("..")) {
            throw new ValidationException("cwd must not traverse outside project root");
        }
    }
}
