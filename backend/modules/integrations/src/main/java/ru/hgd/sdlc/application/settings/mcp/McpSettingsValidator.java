package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class McpSettingsValidator {
    private static final Pattern CANONICAL_NAME = Pattern.compile("[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> ROOT_FIELDS = Set.of("server_name", "connection", "environment", "headers");
    private static final Set<String> AUTH_FIELDS = Set.of("type", "token");
    private static final Set<String> VALUE_FIELDS = Set.of("kind", "value", "secret_id");

    /** Return a private, canonical draft for preview, diagnostics and persistence. */
    public ObjectNode validate(String canonicalName, JsonNode input) {
        String name = validateCanonicalName(canonicalName);
        if (input == null || !input.isObject()) {
            throw new ValidationException("config must be an object");
        }
        ObjectNode config = input.deepCopy();
        config.put("server_name", name);
        validateFields(config, ROOT_FIELDS);
        JsonNode connection = config.get("connection");
        if (connection == null || !connection.isObject()) {
            throw new ValidationException("connection is required");
        }
        McpSecretBinding.removeInactiveToken(config);
        normalizeKind(connection.at("/auth/token"));
        for (var entry : config.path("headers")) normalizeKind(entry.path("value"));
        for (var entry : config.path("environment")) normalizeKind(entry.path("value"));
        String type = requireText(connection, "type").toUpperCase(Locale.ROOT);
        if ("LOCAL_COMMAND".equals(type)) {
            requireText(connection, "command");
            validateStringArray(connection, "args");
            validateCwd(connection.get("cwd"));
        } else if ("REMOTE_ENDPOINT".equals(type)) {
            requireText(connection, "url");
            validateAuth(connection.get("auth"));
            validateHeaders(config.get("headers"), "BEARER".equals(connection.at("/auth/type").asText()));
        } else {
            throw new ValidationException("connection.type must be LOCAL_COMMAND or REMOTE_ENDPOINT");
        }
        validateEnvironment(config.get("environment"));
        return config;
    }

    private static void normalizeKind(JsonNode value) {
        if (value instanceof ObjectNode object && object.path("kind").isTextual()) {
            object.put("kind", object.get("kind").asText().trim().toUpperCase(Locale.ROOT));
        }
    }

    public McpTransport resolveTransport(JsonNode config) {
        String type = config == null ? "" : config.path("connection").path("type").asText("").trim().toUpperCase(Locale.ROOT);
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
        String type = requireText(auth, "type").toUpperCase(Locale.ROOT);
        ((ObjectNode) auth).put("type", type);
        if ("NONE".equals(type)) {
            return;
        }
        if (!"BEARER".equals(type)) {
            throw new ValidationException("connection.auth.type must be NONE or BEARER");
        }
        validateValue(auth.get("token"), "connection.auth.token", true);
    }

    private String validateCanonicalName(String canonicalName) {
        String normalized = canonicalName == null ? "" : canonicalName.trim().toLowerCase(Locale.ROOT);
        if (!CANONICAL_NAME.matcher(normalized).matches()) {
            throw new ValidationException("canonical_name must use lowercase letters, digits, '-' or '_'");
        }
        return normalized;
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
        var names = new HashSet<String>();
        environment.forEach(entry -> {
            if (!entry.isObject()) {
                throw new ValidationException("environment entries must be objects");
            }
            validateEnvName(entry.get("name"), "environment.name", true);
            String name = McpEnvironmentNameUtil.comparisonKey(McpTransport.STDIO, entry.get("name").asText());
            if (!names.add(name)) throw new McpValidationException("ENV_CONFLICT", "Duplicate MCP environment variable");
            validateValue(entry.get("value"), "environment.value", true);
        });
    }

    private void validateHeaders(JsonNode headers, boolean bearer) {
        if (headers == null || headers.isNull()) {
            return;
        }
        if (!headers.isArray()) {
            throw new ValidationException("headers must be an array");
        }
        var names = new HashSet<String>();
        if (bearer) names.add("authorization");
        headers.forEach(entry -> {
            if (!entry.isObject()) {
                throw new ValidationException("headers entries must be objects");
            }
            if (!names.add(McpEnvironmentNameUtil.comparisonKey(McpTransport.HTTP, requireText(entry, "name")))) {
                throw new McpValidationException("HEADER_CONFLICT", "Duplicate MCP HTTP header or conflicting Bearer authorization");
            }
            validateValue(entry.get("value"), "headers.value", true);
        });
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
        String kind = kindNode.asText();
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
