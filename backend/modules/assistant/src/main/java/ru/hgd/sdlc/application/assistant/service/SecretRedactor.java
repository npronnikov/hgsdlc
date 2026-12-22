package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

// Patterns run in fixed order (PEM first); sentinels carry no trigger bytes so redact() is idempotent. Use redactJson for JSON.
public final class SecretRedactor {
    private SecretRedactor() {}

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Platform secret-bearing JSON keys (scm_providers.api_token, mcp_server_secrets.secret_value):
    // values have no recognizable format, so in JSON they are caught by key name.
    private static final Set<String> SECRET_VALUE_KEYS = Set.of("apitoken", "secretvalue", "scmpat");
    private static final Pattern KEY_SEPARATORS = Pattern.compile("[_-]");

    public static String redact(String input) {
        return ru.hgd.sdlc.domain.shared.util.SecretText.redact(input);
    }

    // Tree-walk per leaf so greedy \S+ can't cross JSON structure; unparseable input falls back to redact() (never leak).
    public static String redactJson(String json) {
        if (json == null || json.isEmpty()) {
            return json;
        }
        try {
            JsonNode tree = MAPPER.readTree(json);
            if (tree == null || tree.isMissingNode()) {
                return redact(json);
            }
            return MAPPER.writeValueAsString(redactNode(tree));
        } catch (Exception ex) {
            return redact(json);
        }
    }

    private static JsonNode redactNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isTextual()) {
            return TextNode.valueOf(redact(node.asText()));
        }
        if (node.isObject()) {
            ObjectNode obj = MAPPER.createObjectNode();
            node.fields().forEachRemaining(e -> obj.set(e.getKey(), redactField(e.getKey(), e.getValue())));
            return obj;
        }
        if (node.isArray()) {
            ArrayNode arr = MAPPER.createArrayNode();
            for (JsonNode element : node) {
                arr.add(redactNode(element));
            }
            return arr;
        }
        return node;
    }

    private static JsonNode redactField(String key, JsonNode value) {
        if (value != null && value.isTextual() && isSecretValueKey(key)) {
            return TextNode.valueOf("[REDACTED:secret_value]");
        }
        return redactNode(value);
    }

    private static boolean isSecretValueKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String normalized = KEY_SEPARATORS.matcher(key.toLowerCase(Locale.ROOT)).replaceAll("");
        return SECRET_VALUE_KEYS.contains(normalized);
    }
}
