package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class BenchmarkJudgeDefaults {
    public static final String CORE_SCHEMA = """
            {"type":"object","additionalProperties":false,"required":["reference","challenger"],
            "properties":{"reference":{"$ref":"#/$defs/metrics"},"challenger":{"$ref":"#/$defs/result"}},
            "$defs":{"metrics":{"type":"object","additionalProperties":false,
            "required":["completeness","correctness","test_coverage","critical_vulnerabilities","critical_errors"],
            "properties":{"completeness":{"type":"integer","minimum":0,"maximum":100},
            "correctness":{"type":"integer","minimum":0,"maximum":100},
            "test_coverage":{"type":"integer","minimum":0,"maximum":100},
            "critical_vulnerabilities":{"type":"integer","minimum":0},
            "critical_errors":{"type":"integer","minimum":0}}},
            "result":{"type":"object","additionalProperties":true,
            "required":["completeness","correctness","test_coverage","critical_vulnerabilities","critical_errors","verdict","summary","findings"],
            "properties":{"completeness":{"type":"integer","minimum":0,"maximum":100},
            "correctness":{"type":"integer","minimum":0,"maximum":100},
            "test_coverage":{"type":"integer","minimum":0,"maximum":100},
            "critical_vulnerabilities":{"type":"integer","minimum":0},
            "critical_errors":{"type":"integer","minimum":0},
            "verdict":{"enum":["PASS","FAIL"]},"summary":{"type":"string"},
            "findings":{"type":"array","items":{"type":"string"}}}}}}
            """;

    private final ObjectMapper json;

    public record Defaults(String language, String instruction, String schemaJson) {}

    public Defaults get(String requestedLanguage) {
        String language = requestedLanguage != null && requestedLanguage.toLowerCase(java.util.Locale.ROOT).startsWith("en")
                ? "en" : "ru";
        try {
            String instruction = new ClassPathResource("benchmark/judge-instruction." + language + ".md")
                    .getContentAsString(StandardCharsets.UTF_8);
            return new Defaults(language, instruction, CORE_SCHEMA);
        } catch (IOException ex) {
            throw new IllegalStateException("Final Judge instruction resource is unavailable", ex);
        }
    }

    public String instruction(String language, String addition) {
        String base = get(language).instruction();
        String extra = addition == null ? "" : addition.trim();
        return extra.isEmpty() ? base : base + "\n## Additional instructions / Дополнительные инструкции\n\n" + extra + "\n";
    }

    public String additionalInstruction(String stored) {
        for (String language : new String[]{"ru", "en"}) {
            String base = get(language).instruction();
            // Saved definitions may still contain the instruction used before workspace links.
            String legacyBase = base.replace("`reference`", "`../base`")
                    .replace("`candidate`", "`../challenger`")
                    .replaceAll("(?m)^(Use the evidence locations supplied for this attempt:|Используй пути к материалам, переданные для этой попытки:).*\\R\\R", "");
            for (String prefix : new String[]{base, legacyBase}) {
                if (stored.startsWith(prefix)) {
                    String remainder = stored.substring(prefix.length()).trim();
                    String heading = "## Additional instructions / Дополнительные инструкции";
                    return remainder.startsWith(heading) ? remainder.substring(heading.length()).trim() : remainder;
                }
            }
        }
        return stored;
    }

    public String schema(String additionJson) {
        if (additionJson == null || additionJson.isBlank()) return CORE_SCHEMA;
        try {
            JsonNode addition = json.readTree(additionJson);
            if (!addition.isObject()) throw invalidSchema();
            for (var fields = addition.fieldNames(); fields.hasNext();) {
                if (!Set.of("properties", "required").contains(fields.next())) throw invalidSchema();
            }
            JsonNode properties = addition.path("properties");
            JsonNode required = addition.path("required");
            if ((!properties.isMissingNode() && !properties.isObject())
                    || (!required.isMissingNode() && !required.isArray())) throw invalidSchema();
            ObjectNode schema = (ObjectNode) json.readTree(CORE_SCHEMA);
            ObjectNode result = (ObjectNode) schema.path("$defs").path("result");
            ObjectNode target = (ObjectNode) result.path("properties");
            if (properties.isObject()) {
                for (var fields = properties.fields(); fields.hasNext();) {
                    var field = fields.next();
                    if (field.getKey().isBlank() || target.has(field.getKey()) || !field.getValue().isObject()) {
                        throw invalidSchema();
                    }
                    target.set(field.getKey(), field.getValue());
                }
            }
            if (required.isArray()) {
                ArrayNode targetRequired = (ArrayNode) result.path("required");
                Set<String> seen = new HashSet<>();
                for (JsonNode field : required) {
                    if (!field.isTextual() || !target.has(field.asText()) || !seen.add(field.asText())) throw invalidSchema();
                    if (!contains(targetRequired, field.asText())) targetRequired.add(field.asText());
                }
            }
            if ((!properties.isObject() || properties.isEmpty())
                    && (!required.isArray() || required.isEmpty())) return CORE_SCHEMA;
            String merged = json.writeValueAsString(schema);
            BenchmarkJudgeSchema.compile(merged);
            return merged;
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw invalidSchema();
        }
    }

    public String additionalSchema(String stored) {
        try {
            JsonNode base = json.readTree(CORE_SCHEMA).path("$defs").path("result");
            JsonNode result = json.readTree(stored).path("$defs").path("result");
            if (!result.isObject()) return "";
            ObjectNode properties = json.createObjectNode();
            result.path("properties").fields().forEachRemaining(field -> {
                if (!base.path("properties").has(field.getKey())) properties.set(field.getKey(), field.getValue());
            });
            ArrayNode required = json.createArrayNode();
            for (JsonNode field : result.path("required")) {
                if (!contains((ArrayNode) base.path("required"), field.asText())) required.add(field.asText());
            }
            if (properties.isEmpty() && required.isEmpty()) return "";
            ObjectNode addition = json.createObjectNode().set("properties", properties);
            if (!required.isEmpty()) addition.set("required", required);
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(addition);
        } catch (JsonProcessingException ex) {
            return "";
        }
    }

    private static boolean contains(ArrayNode array, String value) {
        for (JsonNode item : array) if (value.equals(item.asText())) return true;
        return false;
    }

    private static ValidationException invalidSchema() {
        return new ValidationException("Additional Final Judge schema must contain result properties and optional required field names without replacing core fields");
    }
}
