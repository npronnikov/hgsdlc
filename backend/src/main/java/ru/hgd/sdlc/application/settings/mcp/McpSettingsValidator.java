package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class McpSettingsValidator {
    private static final int CANONICAL_NAME_MAX = 255;
    private static final int BINDING_KEY_MAX = 512;
    private static final Pattern CANONICAL_NAME = Pattern.compile("[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> ROOT_FIELDS = Set.of("server_name", "connection", "environment", "headers");
    private static final Set<String> AUTH_FIELDS = Set.of("type", "token");
    private static final Set<String> VALUE_FIELDS = Set.of("kind", "value", "secret_id");

    public void validate(String canonicalName, JsonNode config) {
        validateCanonicalName(canonicalName);
        if (config == null || !config.isObject()) {
            throw new ValidationException("config must be an object");
        }
        validateFields(config, ROOT_FIELDS);
        JsonNode connection = config.get("connection");
        if (connection == null || !connection.isObject()) {
            throw new ValidationException("connection is required");
        }
        String type = requireText(connection, "type").toUpperCase();
        if ("LOCAL_COMMAND".equals(type)) {
            requireText(connection, "command");
            validateStringArray(connection, "args");
            validateCwd(connection.get("cwd"));
        } else if ("REMOTE_ENDPOINT".equals(type)) {
            requireText(connection, "url");
            validateAuth(connection.get("auth"));
            validateHeaders(config.get("headers"));
        } else {
            throw new ValidationException("connection.type must be LOCAL_COMMAND or REMOTE_ENDPOINT");
        }
        validateEnvironment(config.get("environment"));
    }

    public McpTransport resolveTransport(JsonNode config) {
        String type = config == null ? "" : config.path("connection").path("type").asText("").trim().toUpperCase();
        if ("LOCAL_COMMAND".equals(type)) {
            return McpTransport.STDIO;
        }
        if ("REMOTE_ENDPOINT".equals(type)) {
            return McpTransport.HTTP;
        }
        throw new ValidationException("connection.type must be LOCAL_COMMAND or REMOTE_ENDPOINT");
    }

    private void validateAuth(JsonNode auth) {
        if (auth == null || auth.isNull()) {
            return;
        }
        if (!auth.isObject()) {
            throw new ValidationException("connection.auth must be an object");
        }
        validateFields(auth, AUTH_FIELDS);
        String type = requireText(auth, "type").toUpperCase();
        if ("NONE".equals(type)) {
            return;
        }
        if (!"BEARER".equals(type)) {
            throw new ValidationException("connection.auth.type must be NONE or BEARER");
        }
        validateValue(auth.get("token"), "connection.auth.token", true);
    }

    private void validateCanonicalName(String canonicalName) {
        String normalized = canonicalName == null ? "" : canonicalName.trim().toLowerCase();
        if (normalized.length() > CANONICAL_NAME_MAX) {
            throw new ValidationException("canonical_name must be at most " + CANONICAL_NAME_MAX + " characters",
                    List.of("canonical_name must be at most " + CANONICAL_NAME_MAX + " characters"),
                    List.of(ValidationViolation.body(ViolationCodes.MAX_LENGTH, "/canonical_name",
                            "canonical_name must be at most " + CANONICAL_NAME_MAX + " characters",
                            java.util.Map.of("max", CANONICAL_NAME_MAX, "unit", "characters"))),
                    false);
        }
        if (!CANONICAL_NAME.matcher(normalized).matches()) {
            throw new ValidationException("canonical_name must use lowercase letters, digits, '-' or '_'");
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

    private String requireText(JsonNode config, String fieldName) {
        JsonNode node = config.get(fieldName);
        if (node == null || !node.isTextual() || node.asText().trim().isEmpty()) {
            throw new ValidationException(fieldName + " is required");
        }
        return node.asText().trim();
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
    }

    private void validateEnvironment(JsonNode environment) {
        if (environment == null || environment.isNull()) {
            return;
        }
        if (!environment.isArray()) {
            throw new ValidationException("environment must be an array");
        }
        for (int i = 0; i < environment.size(); i++) {
            JsonNode entry = environment.get(i);
            if (!entry.isObject()) {
                throw new ValidationException("environment entries must be objects");
            }
            validateEnvName(entry.get("name"), "environment.name", true);
            validateValue(entry.get("value"), "environment.value", true);
            // V09: итоговый SECRET binding key ("env:"+name) не длиннее 512 —
            // имя отклоняется до записи server/secret store.
            validateBindingKeyLength(entry, "env:", "/environment/" + i + "/name");
        }
    }

    private void validateHeaders(JsonNode headers) {
        if (headers == null || headers.isNull()) {
            return;
        }
        if (!headers.isArray()) {
            throw new ValidationException("headers must be an array");
        }
        for (int i = 0; i < headers.size(); i++) {
            JsonNode entry = headers.get(i);
            if (!entry.isObject()) {
                throw new ValidationException("headers entries must be objects");
            }
            requireText(entry, "name");
            validateValue(entry.get("value"), "headers.value", true);
            validateBindingKeyLength(entry, "header:", "/headers/" + i + "/name");
        }
    }

    private void validateBindingKeyLength(JsonNode entry, String prefix, String namePath) {
        JsonNode value = entry.get("value");
        boolean secret = value != null && value.isObject()
                && "SECRET".equalsIgnoreCase(value.path("kind").asText(""));
        if (!secret) {
            return;
        }
        String bindingKey = prefix + entry.path("name").asText("");
        if (bindingKey.length() > BINDING_KEY_MAX) {
            throw new ValidationException(
                    "name must be at most " + (BINDING_KEY_MAX - prefix.length()) + " characters",
                    List.of("name must be at most " + (BINDING_KEY_MAX - prefix.length()) + " characters"),
                    List.of(ValidationViolation.body(ViolationCodes.MAX_LENGTH, namePath,
                            "name must be at most " + (BINDING_KEY_MAX - prefix.length()) + " characters",
                            java.util.Map.of("max", BINDING_KEY_MAX - prefix.length(), "unit", "characters"))),
                    false);
        }
    }

    private void validateValue(JsonNode value, String fieldName, boolean required) {
        if (value == null || value.isNull()) {
            if (required) {
                throw new ValidationException(fieldName + " is required");
            }
            return;
        }
        if (!value.isObject()) {
            throw new ValidationException(fieldName + " must be an object");
        }
        validateFields(value, VALUE_FIELDS);
        JsonNode kindNode = value.get("kind");
        if (kindNode == null || !kindNode.isTextual() || kindNode.asText().trim().isEmpty()) {
            throw new ValidationException(fieldName + ".kind is required");
        }
        String kind = kindNode.asText().trim().toUpperCase();
        if ("PLAIN".equals(kind)) {
            requireText(value, "value");
            return;
        }
        if (!"SECRET".equals(kind)) {
            throw new ValidationException(fieldName + ".kind must be PLAIN or SECRET");
        }
        boolean hasInlineValue = value.hasNonNull("value") && value.get("value").isTextual() && !value.get("value").asText().isBlank();
        boolean hasSecretId = value.hasNonNull("secret_id") && value.get("secret_id").isTextual() && !value.get("secret_id").asText().isBlank();
        if (!hasInlineValue && !hasSecretId) {
            throw new ValidationException(fieldName + " secret value is required");
        }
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
        if (!value.startsWith("${PROJECT_ROOT}")) {
            throw new ValidationException("cwd must be inside ${PROJECT_ROOT}");
        }
        String resolved = value.replace("${PROJECT_ROOT}", "/project");
        Path normalized = Path.of(resolved).normalize();
        if (!normalized.startsWith(Path.of("/project"))) {
            throw new ValidationException("cwd must not traverse outside project root");
        }
    }
}
