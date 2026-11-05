package ru.hgd.sdlc.application.shared.content;

import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.domain.auth.TeamRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.io.IOException;
import java.io.InputStream;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Проверка структуры документа JSON Schema с полной диагностической проекцией:
 * все обнаруженные нарушения возвращаются упорядоченно (path, затем type) с
 * полными JSON Pointer путями вместо одной произвольной ошибки. Явное
 * усечение ставится при лимите коллекционера. Окончательный application
 * boundary check применяется даже если схема строку пропустила.
 *
 * <p>Параметры нарушений строятся только из безопасных данных (имена полей,
 * лимиты, ожидаемые типы). Отклонённое значение (arguments enum-валидатора
 * содержит его) в сообщение и params не попадает.
 */
@Component
public class JsonSchemaValidator {
    private final JsonSchemaFactory schemaFactory;
    private final ObjectMapper objectMapper;
    private final Map<String, JsonSchema> schemaCache;

    public JsonSchemaValidator(ObjectMapper objectMapper) {
        this.schemaFactory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        this.objectMapper = objectMapper;
        this.schemaCache = new ConcurrentHashMap<>();
    }

    public void validate(JsonNode instance, String schemaPath) {
        validate(instance, schemaPath, "");
    }

    /**
     * @param pathPrefix префикс wire-пути вложенного документа (например
     *                   {@code /flow_yaml}); пустая строка — путь относительно корня схемы.
     */
    public void validate(JsonNode instance, String schemaPath, String pathPrefix) {
        JsonSchema schema = schemaCache.computeIfAbsent(schemaPath, this::loadSchema);
        Set<ValidationMessage> errors = schema.validate(instance);
        if (errors.isEmpty()) {
            return;
        }
        List<ValidationMessage> ordered = errors.stream()
                .sorted(Comparator.comparing((ValidationMessage m) -> m.getPath() == null ? "" : m.getPath())
                        .thenComparing(m -> m.getType() == null ? "" : m.getType()))
                .toList();
        boolean truncated = ordered.size() > ViolationCollector.MAX_VIOLATIONS;
        String prefix = pathPrefix == null ? "" : pathPrefix;
        List<ValidationViolation> violations = ordered.stream()
                .limit(ViolationCollector.MAX_VIOLATIONS)
                .map(message -> toViolation(message, prefix))
                // Финальная сортировка по вычисленному wire-пути: required-ошибки
                // различаются именем поля из arguments, а не путём родителя.
                .sorted(Comparator.comparing(ValidationViolation::path)
                        .thenComparing(ValidationViolation::code))
                .toList();
        throw ValidationException.ofViolations(violations, truncated);
    }

    private ValidationViolation toViolation(ValidationMessage message, String prefix) {
        String type = message.getType() == null ? "" : message.getType();
        String path = prefix + schemaPathToJsonPointer(message.getPath());
        // networknt 1.0.x: arguments НЕ включают at — только дополнительные аргументы сообщения.
        String[] args = message.getArguments() == null ? new String[0] : message.getArguments();
        String label = label(path);
        switch (type) {
            case "required": {
                String field = args.length > 0 && args[0] != null ? args[0] : "";
                String fieldPath = field.isEmpty() ? path : path + "/" + StorageConstraints.escapeSegment(field);
                return ValidationViolation.body(ViolationCodes.REQUIRED, fieldPath,
                        label(fieldPath) + " is required");
            }
            case "type": {
                // arguments: [фактический тип, ожидаемый тип]
                String expected = args.length > 1 && args[1] != null
                        ? args[1].toLowerCase(Locale.ROOT)
                        : "the expected type";
                return ValidationViolation.body(ViolationCodes.INVALID_TYPE, path,
                        label + " must be " + expected, Map.of("expected_type", expected));
            }
            case "enum":
                // arguments[0] содержит отклонённое значение — не используем.
                return ValidationViolation.body(ViolationCodes.INVALID_VALUE, path,
                        label + " has an invalid value");
            case "maxLength":
                return lengthViolation(path, label, args);
            case "minLength":
                return numericViolation(ViolationCodes.INVALID_VALUE, path, label, args, "min");
            case "pattern":
            case "format":
                return ValidationViolation.body(ViolationCodes.INVALID_FORMAT, path,
                        label + " has invalid format");
            case "additionalProperties":
                return ValidationViolation.body(ViolationCodes.INVALID_VALUE, path,
                        label + " does not allow unknown properties");
            case "minimum":
            case "exclusiveMinimum":
                return numericViolation(ViolationCodes.INVALID_VALUE, path, label, args, "min");
            case "maximum":
            case "exclusiveMaximum":
                return numericViolation(ViolationCodes.INVALID_VALUE, path, label, args, "max");
            case "minItems":
                return itemsViolation(path, label, args, "min");
            case "maxItems":
                return itemsViolation(path, label, args, "max");
            default:
                return ValidationViolation.body(ViolationCodes.VALIDATION_FAILED, path,
                        label + " failed schema validation");
        }
    }

    private ValidationViolation lengthViolation(String path, String label, String[] args) {
        Integer max = asInt(args.length > 0 ? args[0] : null);
        if (max == null) {
            return ValidationViolation.body(ViolationCodes.INVALID_VALUE, path, label + " is too long");
        }
        return ValidationViolation.body(ViolationCodes.MAX_LENGTH, path,
                label + " must be at most " + max + " " + StorageConstraints.UNIT_CHARACTERS,
                Map.of("max", max, "unit", StorageConstraints.UNIT_CHARACTERS));
    }

    private ValidationViolation numericViolation(String code, String path, String label, String[] args, String key) {
        Integer bound = asInt(args.length > 0 ? args[0] : null);
        if (bound == null) {
            return ValidationViolation.body(ViolationCodes.INVALID_VALUE, path, label + " has an invalid value");
        }
        return ValidationViolation.body(code, path,
                label + " must be " + ("min".equals(key) ? "at least " : "at most ") + bound,
                Map.of(key, bound));
    }

    private ValidationViolation itemsViolation(String path, String label, String[] args, String key) {
        Integer bound = asInt(args.length > 0 ? args[0] : null);
        if (bound == null) {
            return ValidationViolation.body(ViolationCodes.INVALID_VALUE, path, label + " has an invalid size");
        }
        return ValidationViolation.body(ViolationCodes.INVALID_VALUE, path,
                label + " must contain " + ("min".equals(key) ? "at least " : "at most ") + bound + " items",
                Map.of(key, bound, "unit", "items"));
    }

    private static Integer asInt(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Человекочитаемое имя поля по последнему сегменту пути. */
    private static String label(String jsonPointer) {
        if (jsonPointer == null || jsonPointer.isEmpty()) {
            return "document";
        }
        int idx = jsonPointer.lastIndexOf('/');
        String leaf = idx < 0 ? jsonPointer : jsonPointer.substring(idx + 1);
        return leaf.isEmpty() ? "document" : leaf;
    }

    /**
     * Конвертирует path networknt ({@code $.nodes[0].id}, {@code $['a-b']}) в
     * RFC 6901 JSON Pointer ({@code /nodes/0/id}) с экранированием сегментов.
     */
    static String schemaPathToJsonPointer(String networkntPath) {
        if (networkntPath == null || networkntPath.isEmpty() || "$".equals(networkntPath)) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        int i = networkntPath.startsWith("$") ? 1 : 0;
        int length = networkntPath.length();
        while (i < length) {
            char c = networkntPath.charAt(i);
            if (c == '.') {
                int start = ++i;
                while (i < length && networkntPath.charAt(i) != '.' && networkntPath.charAt(i) != '[') {
                    i++;
                }
                out.append('/').append(StorageConstraints.escapeSegment(networkntPath.substring(start, i)));
            } else if (c == '[') {
                if (i + 1 < length && networkntPath.charAt(i + 1) == '\'') {
                    int close = networkntPath.indexOf("']", i + 2);
                    if (close < 0) {
                        break;
                    }
                    out.append('/').append(StorageConstraints.escapeSegment(
                            networkntPath.substring(i + 2, close).replace("''", "'")));
                    i = close + 2;
                } else {
                    int start = ++i;
                    while (i < length && networkntPath.charAt(i) != ']') {
                        i++;
                    }
                    out.append('/').append(StorageConstraints.escapeSegment(networkntPath.substring(start, i)));
                    if (i < length) {
                        i++;
                    }
                }
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private JsonSchema loadSchema(String schemaPath) {
        try (InputStream inputStream = new ClassPathResource(schemaPath).getInputStream()) {
            JsonNode schemaNode = objectMapper.readTree(inputStream);
            JsonNode approvalRole = schemaNode.path("$defs").path("approval_role");
            if (approvalRole.isObject()) {
                var values = objectMapper.createArrayNode();
                for (var role : TeamRole.values()) values.add(role.name());
                ((ObjectNode) approvalRole).set("enum", values);
            }
            return schemaFactory.getSchema(schemaNode);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load schema: " + schemaPath, ex);
        }
    }
}
