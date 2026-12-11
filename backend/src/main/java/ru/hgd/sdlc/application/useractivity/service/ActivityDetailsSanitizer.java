package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Санитизация details_json: в журнал попадают идентификаторы и факты, а не значения секретов.
 * Маскировка идёт и по ключу (password/token/secret/…), и по значению (шаблоны ключей,
 * PEM, JWT — {@link SecretRedactor} ассистента), плюс пределы глубины и размера.
 */
@Component
public class ActivityDetailsSanitizer {

    static final int MAX_STRING_LENGTH = 500;
    static final int MAX_KEYS = 40;
    static final int MAX_LIST_ITEMS = 50;
    static final int MAX_DEPTH = 7;
    static final int MAX_JSON_LENGTH = 16_000;

    private static final Pattern SECRET_KEY = Pattern.compile(
            "password|passwd|pwd|secret|token|credential|private_key|api_key|apikey|key_hash"
                    + "|authorization|cookie|passphrase");
    /** Журнал маскирует строже общего редактора: секрет, присвоенный любым из этих имён, и пароль в адресе. */
    private static final Pattern NAMED_SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|api[_-]?key|credentials?)\\s*[=:]\\s*[^\\s,;]+");
    private static final Pattern URL_PASSWORD = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://[^/\\s:@]+:)[^@\\s/]+@");
    /** Секрет по имени ключа — всегда, кроме счётчиков и флагов: число или логическое значение под таким именем — не секрет. */
    private static final Pattern SECRET_KEY_EXCEPT_COUNTER = Pattern.compile(
            "(?:_tokens?|token_usage|_usage|_count|_counter|_limit|_quota|_budget)$|^(?:has|is|was)_[a-z0-9_]*token|_token_set$|^token_set$");

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    public ActivityDetailsSanitizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** Возвращает JSON sanitized-деталей или null, если деталей нет. */
    public String toJson(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        Map<String, Object> sanitized = sanitizeMap(details, 1);
        try {
            String json = objectMapper.writeValueAsString(sanitized);
            if (json.length() > MAX_JSON_LENGTH) {
                return "{\"_truncated\":true}";
            }
            return json;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return "{\"_unserializable\":true}";
        }
    }

    /** Применяет те же правила к уже разобранному JSON — например, к старому значению настройки. */
    public String sanitizeValue(Object value) {
        if (value == null) {
            return null;
        }
        Object sanitized = sanitizeValue(value, 1);
        return sanitized instanceof String text ? text : String.valueOf(sanitized);
    }

    /** true, если имя ключа похоже на секрет: значение в журнал не попадает никогда. */
    public boolean isSecretKey(String key) {
        return key != null && SECRET_KEY.matcher(normalizeKey(key)).find();
    }

    /** {@code X-Api-Key} и {@code x.api.key} — тот же ключ, что {@code x_api_key}. */
    private static String normalizeKey(String key) {
        return key.toLowerCase(Locale.ROOT).replace('-', '_').replace('.', '_').replace(' ', '_');
    }

    private boolean isSecretEntry(String key, Object value) {
        if (!isSecretKey(key)) {
            return false;
        }
        // счётчики токенов и факт наличия токена — числа и флаги, а не значение секрета
        boolean counterOrFlag = (value instanceof Number || value instanceof Boolean)
                && SECRET_KEY_EXCEPT_COUNTER.matcher(key.toLowerCase(Locale.ROOT)).find();
        return !counterOrFlag;
    }

    private Map<String, Object> sanitizeMap(Map<?, ?> source, int depth) {
        Map<String, Object> result = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (count++ >= MAX_KEYS) {
                result.put("_truncated", true);
                break;
            }
            String key = String.valueOf(entry.getKey());
            result.put(cut(key, 128), isSecretEntry(key, entry.getValue()) ? "[redacted]" : sanitizeValue(entry.getValue(), depth + 1));
        }
        return result;
    }

    private Object sanitizeValue(Object value, int depth) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (depth > MAX_DEPTH) {
            return "[truncated]";
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeMap(map, depth);
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> result = new ArrayList<>();
            int count = 0;
            for (Object item : iterable) {
                if (count++ >= MAX_LIST_ITEMS) {
                    result.add("[truncated]");
                    break;
                }
                result.add(sanitizeValue(item, depth + 1));
            }
            return result;
        }
        if (value.getClass().isArray()) {
            return sanitizeValue(java.util.Arrays.asList((Object[]) value), depth);
        }
        String text = redactEmbeddedJson(String.valueOf(value), depth);
        text = SecretRedactor.redact(text);
        text = NAMED_SECRET_ASSIGNMENT.matcher(text).replaceAll("[redacted]");
        text = URL_PASSWORD.matcher(text).replaceAll("$1[redacted]@");
        return cut(text, MAX_STRING_LENGTH);
    }

    /**
     * JSON строкой — например, значение настройки {@code agent_settings_json}: ключи такой строки
     * маскируются как ключи объекта, а не как текст. Строка остаётся строкой.
     */
    private String redactEmbeddedJson(String text, int depth) {
        String trimmed = text.strip();
        if (trimmed.length() < 2 || trimmed.charAt(0) != '{' && trimmed.charAt(0) != '[') {
            return text;
        }
        try {
            Object parsed = objectMapper.readValue(trimmed, Object.class);
            if (!(parsed instanceof Map<?, ?>) && !(parsed instanceof List<?>)) {
                return text;
            }
            Object sanitized = sanitizeValue(parsed, depth);
            String leading = text.substring(0, text.indexOf(trimmed));
            String trailing = text.substring(text.indexOf(trimmed) + trimmed.length());
            return leading + objectMapper.writeValueAsString(sanitized) + trailing;
        } catch (com.fasterxml.jackson.core.JsonProcessingException notJson) {
            return text;
        }
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
