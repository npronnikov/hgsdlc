package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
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
    /** Ключ деталей события, под которым журнал называет идентификаторы показанных записей. */
    static final String SHOWN_IDS = "shown_ids";
    /** Ключ деталей события для именованных списков внутри объекта ответа (имя списка → идентификаторы). */
    static final String SHOWN_LISTS = "shown_lists";
    /** Столько идентификаторов показанных записей событие просмотра называет (хвост списка). */
    static final int MAX_SHOWN_IDS = 100;
    static final int MAX_DEPTH = 7;
    static final int MAX_JSON_LENGTH = 16_000;
    /** Сколько фрагментов текста разбирается как JSON; дальше остаются только шаблоны значений. */
    static final int MAX_JSON_ATTEMPTS = 50;

    private static final String SECRET_KEY_WORDS =
            "password|passwd|pwd|secret|token|credential|private_key|api_key|apikey|key_hash"
                    + "|authorization|cookie|passphrase|certificate_key"
                    + "|license_key|signing_key|encryption_key|ssh_key|access_key|bearer";
    /**
     * Те же имена там, где разделители не нормализуются: {@code x-api-key}, {@code "github_token"},
     * {@code licenseKey}.
     */
    private static final String SECRET_KEY_NAMES = SECRET_KEY_WORDS.replace("_", "[-_. ]?");
    private static final Pattern SECRET_KEY = Pattern.compile(SECRET_KEY_NAMES);
    /**
     * {@code key} и {@code auth} — имена секрета только как имя поля целиком ({@code "key": "…"},
     * {@code headers.key}, {@code x-auth}): {@code context_key} и {@code changed_keys} — идентификатор
     * и список имён, а не значение.
     */
    private static final Pattern WHOLE_SECRET_NAME = Pattern.compile("(?:^|[.-])(?:key|auth)$");
    private static final Pattern WHOLE_AUTH_NAME = Pattern.compile("(?:^|[.-])auth$");
    /**
     * Журнал маскирует строже общего редактора: секрет, присвоенный любым из этих имён
     * (в том числе сокращённым {@code pw=}, {@code tok=}, {@code pk=} и с префиксом: {@code callback_token=}),
     * и пароль в адресе.
     */
    private static final Pattern NAMED_SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:[a-z0-9]+_)*(?:" + SECRET_KEY_NAMES + "|key|auth|pw|tok|pk|sig)\\s*[=:]\\s*"
                    + "(?:\"[^\"\\\\]*\"|'[^']*'|[^\\s,;]+)");
    /** Ключ JSON в свободном тексте без объекта вокруг — {@code "token": "…"}: значение маскируется, как в разобранном JSON. */
    private static final Pattern QUOTED_SECRET_KEY = Pattern.compile(
            "(?i)(\"(?:[^\"]*?(?:" + SECRET_KEY_NAMES + ")|(?:[^\"]*[.-])?(?:key|auth))\"\\s*:\\s*)"
                    + "(?:\"(?:[^\"\\\\]|\\\\.)*\"|'[^']*'|[^\\s,;}\\]]+)");
    /** Пароль в адресе — до первого {@code @}; закодированный {@code %40} внутри пароля его не кончает, а в конце — кончает. */
    private static final Pattern URL_PASSWORD = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://[^/\\s:@]+:)((?:[^@\\s/]|%40)+)(?:@|%40)");
    /**
     * Закодированный разделитель — тот же разделитель для шаблонов значений: {@code password%3D…},
     * {@code password&#61;…}, {@code user%3A…@host}.
     */
    private static final Pattern ENCODED_EQUALS = Pattern.compile("(?i)%3d|&#(?:61|x3d);?");
    private static final Pattern ENCODED_COLON = Pattern.compile("(?i)%3a|&#(?:58|x3a);?");
    /** Секрет по имени ключа — всегда, кроме счётчиков и флагов: число или логическое значение под таким именем — не секрет. */
    private static final Pattern SECRET_KEY_EXCEPT_COUNTER = Pattern.compile(
            "(?:_tokens?|token_usage|_usage|_count|_counter|_limit|_quota|_budget)$|^(?:has|is|was)_[a-z0-9_]*token|_token_set$|^token_set$");
    /** Запись числа или флага строкой — так хранятся значения настроек и их разница «было — стало». */
    private static final Pattern NUMBER_OR_FLAG = Pattern.compile("(?i)-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?|true|false");
    /** PEM-блок — сертификат или ключ: содержимое настройки, а не её параметр. */
    private static final Pattern PEM_BLOCK = Pattern.compile("-----BEGIN [A-Z0-9]+(?: [A-Z0-9]+)*-----");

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

    /** true, если имя ключа похоже на секрет. Исключение — числа и флаги под счётным именем, см. {@link #isSecretValue}. */
    public boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return SECRET_KEY.matcher(normalizeKey(key)).find() || WHOLE_SECRET_NAME.matcher(lower).find();
    }

    /**
     * Значение настройки, которое журнал показывает только фактом изменения: секрет по имени ключа
     * или PEM-блок (сертификат, ключ) — содержимое, а не параметр. Число или флаг под счётным именем
     * ({@code assistant_staleness_margin_tokens}) — не секрет: в журнале остаётся разница «было — стало».
     *
     * @param values старое и новое значение; {@code null} — значения нет
     */
    public boolean isSecretValue(String key, String... values) {
        if (Arrays.stream(values).anyMatch(value -> value != null && PEM_BLOCK.matcher(value).find())) {
            return true;
        }
        return isSecretKey(key) && !(counterName(key) && Arrays.stream(values).allMatch(ActivityDetailsSanitizer::literal));
    }

    /** {@code X-Api-Key} и {@code x.api.key} — тот же ключ, что {@code x_api_key}. */
    private static String normalizeKey(String key) {
        return key.toLowerCase(Locale.ROOT).replace('-', '_').replace('.', '_').replace(' ', '_');
    }

    private boolean isSecretEntry(String key, Object value) {
        return isSecretKey(key) && !counterOrFlag(key, value) && !authSection(key, value);
    }

    // счётчики токенов и факт наличия токена — числа и флаги, а не значение секрета
    private static boolean counterOrFlag(String key, Object value) {
        if (!counterName(key)) {
            return false;
        }
        if (value instanceof Map<?, ?> diff) {
            // разница настройки приходит объектом {old, new} со строками
            return diff.keySet().stream().allMatch(name -> "old".equals(name) || "new".equals(name))
                    && diff.values().stream().allMatch(ActivityDetailsSanitizer::literal);
        }
        return literal(value);
    }

    /**
     * Раздел входа под именем {@code auth} ({@code connection.auth: {тип, токен}}) — не секрет:
     * его поля судятся по своим именам. Скаляр под этим именем — и разница скаляра — секрет.
     */
    private static boolean authSection(String key, Object value) {
        if (!(value instanceof Map<?, ?> section) || !WHOLE_AUTH_NAME.matcher(key.toLowerCase(Locale.ROOT)).find()) {
            return false;
        }
        boolean scalarDiff = !section.isEmpty() && section.keySet().stream().allMatch(name -> "old".equals(name) || "new".equals(name))
                && section.values().stream().anyMatch(item -> item != null && !(item instanceof Map<?, ?>));
        return !scalarDiff;
    }

    private static boolean counterName(String key) {
        return SECRET_KEY_EXCEPT_COUNTER.matcher(normalizeKey(key)).find();
    }

    private static boolean literal(Object value) {
        return value == null || value instanceof Number || value instanceof Boolean
                || value instanceof String text && NUMBER_OR_FLAG.matcher(text).matches();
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
            // идентификаторы показанных записей — хвост списка: их больше, чем элементов в остальных списках
            if (SHOWN_IDS.equals(key) && entry.getValue() instanceof Iterable<?> ids && !isSecretEntry(key, ids)) {
                result.put(key, sanitizeList(ids, depth + 1, MAX_SHOWN_IDS));
                continue;
            }
            if (SHOWN_LISTS.equals(key) && entry.getValue() instanceof Map<?, ?> lists && !isSecretEntry(key, lists)) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> named : lists.entrySet()) {
                    copy.put(cut(String.valueOf(named.getKey()), 128), named.getValue() instanceof Iterable<?> ids
                            ? sanitizeList(ids, depth + 1, MAX_SHOWN_IDS) : sanitizeValue(named.getValue(), depth + 1));
                }
                result.put(key, copy);
                continue;
            }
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
            return sanitizeList(iterable, depth, MAX_LIST_ITEMS);
        }
        if (value.getClass().isArray()) {
            return sanitizeValue(Arrays.asList((Object[]) value), depth);
        }
        return cut(redactEmbeddedJson(String.valueOf(value), depth), MAX_STRING_LENGTH);
    }

    private List<Object> sanitizeList(Iterable<?> iterable, int depth, int limit) {
        List<Object> result = new ArrayList<>();
        int count = 0;
        for (Object item : iterable) {
            if (count++ >= limit) {
                result.add("[truncated]");
                break;
            }
            result.add(sanitizeValue(item, depth + 1));
        }
        return result;
    }

    /**
     * JSON — целиком или внутри свободного текста ({@code config={"token": "…"}}) — маскируется
     * по ключам, как разобранный объект; между фрагментами JSON действуют шаблоны значений.
     * К собранному JSON шаблоны не применяются: {@code "password":"…","model":"…"} для них —
     * одно значение до пробела, и за секретом уходят несекретные соседи. Строка остаётся строкой.
     */
    private String redactEmbeddedJson(String text, int depth) {
        StringBuilder masked = new StringBuilder(text.length());
        int plain = 0;
        int attempts = 0;
        for (int i = 0; i < text.length() && attempts < MAX_JSON_ATTEMPTS; i++) {
            if (text.charAt(i) != '{' && text.charAt(i) != '[') {
                continue;
            }
            attempts++;
            // значение, которое целиком является JSON, разбирается одним фрагментом, каким бы большим оно ни было
            boolean wholeValue = text.substring(0, i).isBlank();
            try (JsonParser parser = objectMapper.getFactory().createParser(wholeValue ? text.substring(i)
                    : text.substring(i, Math.min(text.length(), i + MAX_JSON_LENGTH)))) {
                JsonToken first = parser.nextToken();
                if (first != JsonToken.START_OBJECT && first != JsonToken.START_ARRAY) {
                    continue;
                }
                Object parsed = objectMapper.readValue(parser, Object.class);
                int end = i + (int) parser.currentLocation().getCharOffset();
                masked.append(redactPatterns(text.substring(plain, i)));
                masked.append(objectMapper.writeValueAsString(sanitizeValue(parsed, depth)));
                plain = end;
                i = end - 1;
            } catch (IOException notJson) {
                // не JSON — обычный текст
            }
        }
        masked.append(redactPatterns(text.substring(plain)));
        return masked.toString();
    }

    /**
     * Шаблоны значений в обычном тексте: ключи JSON, известные форматы ключей, назначение по имени,
     * пароль в адресе. Закодированный разделитель прячет назначение секрета от шаблонов, поэтому
     * они применяются и к копии с декодированными разделителями; она находит всё, что находит
     * исходный текст, так что остаётся её результат, когда в ней что-то нашлось.
     */
    private static String redactPatterns(String text) {
        String masked = plainPatterns(text);
        String decoded = ENCODED_EQUALS.matcher(text).replaceAll("=");
        decoded = ENCODED_COLON.matcher(decoded).replaceAll(":");
        if (decoded.equals(text)) {
            return masked;
        }
        String decodedMasked = plainPatterns(decoded);
        return decodedMasked.equals(decoded) ? masked : decodedMasked;
    }

    private static String plainPatterns(String text) {
        String masked = QUOTED_SECRET_KEY.matcher(text).replaceAll("$1[redacted]");
        masked = SecretRedactor.redact(masked);
        masked = NAMED_SECRET_ASSIGNMENT.matcher(masked).replaceAll("[redacted]");
        return URL_PASSWORD.matcher(masked).replaceAll("$1[redacted]@");
    }

    private String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
