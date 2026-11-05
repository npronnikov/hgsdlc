package ru.hgd.sdlc.application.assistant.service;

import ru.hgd.sdlc.application.shared.security.SecretRedactor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.assistant.model.ChatContext;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class AssistantContextRender {

    private AssistantContextRender() {}

    /** Head-cap a free-text field, marking the cut so it reads as truncated, not whole. */
    public static String capHead(String s, int maxChars) {
        if (s == null || s.length() <= maxChars) {
            return s;
        }
        return s.substring(0, maxChars) + "…[truncated]";
    }

    /** Tail-cap by bytes (keeps the most recent tail). */
    public static String tailOf(String content, int maxBytes) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        return content.length() <= maxBytes ? content : content.substring(content.length() - maxBytes);
    }

    /** Tail-cap by lines first, then by bytes (node-log style). */
    public static String tailOf(String content, int maxLines, int maxBytes) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        String[] lines = content.split("\n", -1);
        int start = Math.max(0, lines.length - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            if (i > start) {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        String tailed = sb.toString();
        if (tailed.length() > maxBytes) {
            tailed = tailed.substring(tailed.length() - maxBytes);
        }
        return tailed;
    }

    /** Lenient UUID parse (null → null, bad format → null, never throws). */
    public static UUID parseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** First non-blank entity id of {@code type} on the context (case-insensitive type match), null if none. */
    public static String firstEntityId(ChatContext context, String type) {
        if (context == null || context.entityIds() == null) {
            return null;
        }
        return context.entityIds().stream()
                .filter(e -> e != null && type.equalsIgnoreCase(e.type()) && e.id() != null && !e.id().isBlank())
                .map(e -> e.id().trim())
                .findFirst().orElse(null);
    }

    /** Null-safe redact: blank/null → null (so the JSON key is omitted). */
    public static String redact(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return SecretRedactor.redact(raw);
    }

    /** Redact BEFORE head-capping: a secret straddling the cap boundary must be fully replaced first. */
    public static String redactCapped(String raw, int maxChars) {
        return capHead(redact(raw), maxChars);
    }

    /** Textual field from a JSON payload; null on missing/invalid (never throws). */
    public static String extractPayloadString(ObjectMapper om, String payloadJson, String fieldName) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = om.readTree(payloadJson);
            JsonNode v = node.get(fieldName);
            if (v != null && v.isTextual()) {
                return v.asText();
            }
        } catch (JsonProcessingException ex) {
            return null;
        }
        return null;
    }

    /** Serialize a map to JSON with a "{@code {}}" fallback on failure. */
    public static String json(ObjectMapper om, Map<String, Object> m) {
        try {
            return om.writeValueAsString(m);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    /** Cap a tag list to {@code cap}, dropping nulls. */
    public static List<String> capTags(List<String> tags, int cap) {
        if (tags == null) {
            return List.of();
        }
        return tags.stream().filter(Objects::nonNull).limit(cap).toList();
    }
}
