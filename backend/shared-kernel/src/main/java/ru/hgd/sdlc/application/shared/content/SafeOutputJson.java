package ru.hgd.sdlc.application.shared.content;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import ru.hgd.sdlc.domain.shared.util.SecretText;

/** Redact decoded values, keeping the JSON structure used by the console. */
public final class SafeOutputJson {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private SafeOutputJson() {}

    public static String summary(String input) {
        return input == null ? null : render(input, true);
    }

    public static String journal(String input) {
        if (input == null) return null;
        var trimmed = input.stripLeading();
        return trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\"")
                ? render(input, false) : SecretText.redactOutput(input);
    }

    private static String render(String input, boolean summary) {
        try {
            var root = JSON.readTree(input);
            if (summary && !root.isObject()) return null;
            return sanitize(root, new SecretText.OutputMask()).toString();
        } catch (JsonProcessingException ignored) {
            // Capped exchange bodies also include plain text and truncated JSON.
            return summary ? null : SecretText.redactOutput(input);
        }
    }

    private static JsonNode sanitize(JsonNode node, SecretText.OutputMask mask) {
        if (node.isTextual()) return TextNode.valueOf(mask.text(node.asText()));
        if (node instanceof ObjectNode object) {
            boolean secretVariable = object.has("value") && (SecretText.sensitiveField(object.path("key").asText(""))
                    || SecretText.sensitiveField(object.path("name").asText("")));
            object.fields().forEachRemaining(entry -> {
                if (SecretText.sensitiveField(entry.getKey()) || (secretVariable && entry.getKey().equals("value"))) {
                    object.put(entry.getKey(), "<redacted>");
                } else {
                    object.set(entry.getKey(), sanitize(entry.getValue(), new SecretText.OutputMask()));
                }
            });
        } else if (node instanceof ArrayNode array) {
            // Adjacent actions can be lines of one quoted value or PEM block.
            for (int i = 0; i < array.size(); i++) array.set(i, sanitize(array.get(i), mask));
        }
        return node;
    }
}
