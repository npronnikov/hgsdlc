package ru.hgd.sdlc.application.useractivity.service;

import lombok.RequiredArgsConstructor;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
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
import java.util.Set;
import java.util.regex.Pattern;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Маскировка сведений события журнала действий: секреты — по имени ключа (в том числе внутри JSON
 * в свободном тексте) и по шаблонам значений; пределы — на строки, ключи, списки и глубину.
 * Событие, не уложившееся в предел целиком, уступает постепенно: сначала длиной строк, затем
 * составом — по приоритету ключей; разница адреса, ключа, режима и статуса уступает последней.
 */
@Component
@RequiredArgsConstructor
public class DefaultActivityDetailsSanitizer implements ActivityDetailsSanitizer {

    /** Ключ деталей события, под которым журнал называет идентификаторы показанных записей. */
    static final String SHOWN_IDS = "shown_ids";
    /** Ключ деталей события для именованных списков внутри объекта ответа (имя списка → идентификаторы). */
    static final String SHOWN_LISTS = "shown_lists";
    /** Признак усечения (в событии и на уровне раздела, где не уложились ключи) и число уступленных ключей события. */
    static final String TRUNCATED = "_truncated";
    static final String DROPPED_KEYS = "_dropped_keys";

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
     * Имя, которым заканчивается слово {@code key} — имя секрета без известного слову-маркера
     * ({@code DEPLOY_KEY}, {@code GPG_KEY}, {@code gpg-key}, {@code deployKey}): значение под ним не
     * узнаётся по форме, поэтому журнал маскирует строже, чем читает имя. Слово стоит отдельно:
     * {@code monkey} — не ключ доступа.
     */
    private static final Pattern SECRET_KEY_SUFFIX = Pattern.compile("(?i:(?:^|[^a-z0-9])key$)|(?<=[a-z0-9])Key$");
    /** Не секрет — ключ, который идентифицирует, а не открывает: контекст, порядок сортировки, идемпотентность. */
    private static final Set<String> IDENTIFIER_KEY_NAMES = Set.of("context_key", "sort_key", "idempotency_key");
    /** Публичный ключ открыт по определению: он проверяет подпись, а не открывает. */
    private static final Pattern PUBLIC_KEY_NAME = Pattern.compile("(?:^|[._-])public_key$");
    /**
     * Имена под словом «токен», которые значат не значение, а сведения о нём: отпечаток ({@code token_fingerprint},
     * {@code subject_sha256} и другие {@code *_fingerprint} — дайджест, по которому значение не восстановить)
     * и срок токена ({@code token_expires_at}). Строка под таким именем — не секрет и не маскируется.
     */
    private static final Pattern TOKEN_FACT_NAME = Pattern.compile("(?:^|_)token_expires_at$|_fingerprint$");
    /**
     * Журнал маскирует строже общего редактора: секрет, присвоенный любым из этих имён
     * (в том числе сокращённым {@code pw=}, {@code tok=}, {@code pk=}, {@code pat=} и с префиксом:
     * {@code callback_token=}), и пароль в адресе.
     */
    private static final Pattern NAMED_SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:[a-z0-9]+_)*(?:" + SECRET_KEY_NAMES + "|key|auth|pw|tok|pk|pat|sig)\\s*[=:]\\s*"
                    + "(?:\"[^\"\\\\]*\"|'[^']*'|[^\\s,;]+)");
    /**
     * Схема учётных данных в свободном тексте без знака присваивания — {@code Token <значение>},
     * {@code Basic <значение>}, {@code PAT <значение>}, {@code password <значение>}, {@code private key <значение>}:
     * заголовок запроса, строка агента и комментарий человека приходят такими, как их написал автор.
     * Значение — одно слово, которое не бывает словом речи: не короче восьми знаков и не из одних
     * строчных букв (подчёркивание и дефис словом не считаются), иначе {@code token limit_reached}
     * и {@code secret validation_failed} теряли бы слова.
     */
    private static final Pattern CREDENTIAL_SCHEME = Pattern.compile(
            "(?<![A-Za-z0-9])((?i:token|basic|pat|password|passwd|pwd|secret|client[_ -]?secret|api[_ -]?key"
                    + "|private[_ -]?key|bearer|access[_ -]?token)\\s+)(?=\\S{8,})(?=[^\\s]*[A-Z0-9.~+/=&!$%@^|])\\S+");
    /**
     * Блок закрытого ключа без строки конца — вставка оборвалась: редактор секретов заменяет только
     * целый блок, остаток маскируется здесь до конца текста.
     */
    private static final Pattern UNTERMINATED_PRIVATE_KEY = Pattern.compile(
            "-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----[\\s\\S]*");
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

    /** Снимки состояния: создание, состояние до удаления. */
    private static final Set<String> SNAPSHOTS = Set.of("created", "before", "after");
    /** Массовые разделы снимка: конфигурация и перечни значений — рядовые параметры, которых бывает десятки. */
    private static final Pattern BULK = Pattern.compile(
            "(?i)^(?:config.*|headers?|environment|env|variables|parameters|args|arguments|files|templates|rules|content)$");
    /**
     * То, что событие уступает последним: по этому читают, куда перенаправлена интеграция, какой ключ
     * задан, включена ли сущность и чья она. Событие, потерявшее такое поле, лжёт умолчанием.
     */
    private static final Pattern ESSENTIAL = Pattern.compile(
            "(?i)(?:^|[._-])(?:host|scheme|port|url|enabled|status|name|token|secret|password|passwd|pwd|key|credential"
                    + "|auth|destination|repository|deleted|effect|error|provider|transport|method|event|type|ids?)(?:$|[._-])");
    private static final int ESSENTIAL_RANK = 5;

    private final ObjectMapper objectMapper;

    /**
     * Возвращает JSON сведений после маскировки или null, если сведений нет. Событие, которое не
     * уложилось в предел, уступает постепенно — длиной строк, затем составом — и называет это
     * признаком {@value #TRUNCATED} и числом уступленных ключей {@value #DROPPED_KEYS}. Целиком оно
     * не теряется: потеря целиком прятала бы за массовой правкой рядовых полей смену адреса и ключа.
     */
    public String toJson(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        String json = write(sanitizeMap(details, 1, AuditJournalDefaults.Sanitizer.MAX_STRING_LENGTH));
        if (json == null || json.length() <= AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH) {
            return json;
        }
        String reduced = reduce(details, AuditJournalDefaults.Sanitizer.COMPACT_STRING_LENGTH);
        return reduced.length() <= AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH ? reduced : reduce(details, AuditJournalDefaults.Sanitizer.MINIMAL_STRING_LENGTH);
    }

    /** Событие с укороченными строками; не уложилось — уступает рядовые ключи, последними — существенные. */
    private String reduce(Map<String, Object> details, int stringLimit) {
        Map<String, Object> reduced = sanitizeMap(details, 1, stringLimit);
        // признак усечения входит в предел сразу: добавленный после усадки, он сам выводил бы событие за предел
        reduced.put(DROPPED_KEYS, 0);
        reduced.put(TRUNCATED, true);
        String json = write(reduced);
        int dropped = 0;
        while (json.length() > AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH - 2 && yieldOne(reduced, new ArrayList<>(), false)) {
            dropped++;
            json = write(reduced);
        }
        // существенные поля уступают, только когда рядовых не осталось: событие обязано уложиться в предел
        while (json.length() > AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH - 2 && yieldOne(reduced, new ArrayList<>(), true)) {
            dropped++;
            json = write(reduced);
        }
        reduced.put(DROPPED_KEYS, dropped);
        json = write(reduced);
        // уступить больше нечему: остаётся признание усечения
        return json.length() > AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH
                ? "{\"" + TRUNCATED + "\":true,\"" + DROPPED_KEYS + "\":" + dropped + "}" : json;
    }

    private String write(Object sanitized) {
        try {
            return objectMapper.writeValueAsString(sanitized);
        } catch (JsonProcessingException ex) {
            return "{\"_unserializable\":true}";
        }
    }

    /**
     * Уступает лист с наименьшим приоритетом (из равных — последний по порядку); опустевшие разделы
     * уходят вслед за ним. false — уступать нечему.
     */
    private static boolean yieldOne(Map<String, Object> details, List<String> path, boolean essentialsToo) {
        Candidate lowest = lowestIn(details, path, List.of(), essentialsToo, null, new int[1]);
        if (lowest == null) {
            return false;
        }
        lowest.parent().remove(lowest.key());
        // пустая оболочка раздела ничего не говорит читателю
        Map<String, Object> emptied = lowest.parent();
        for (int i = lowest.steps().size() - 1; i >= 0 && emptied.isEmpty(); i--) {
            Step step = lowest.steps().get(i);
            step.parent().remove(step.key());
            emptied = step.parent();
        }
        return true;
    }

    /** Раздел, в котором лежит следующий: нужно, чтобы убрать опустевший раздел из его собственного раздела. */
    private record Step(Map<String, Object> parent, String key) {
    }

    private record Candidate(int rank, int order, Map<String, Object> parent, String key, List<Step> steps) {
    }

    /** Лист с наименьшим приоритетом во всём событии; вложенные разделы раскрываются. */
    private static Candidate lowestIn(Map<String, Object> map, List<String> path, List<Step> steps,
                                      boolean essentialsToo, Candidate lowest, int[] order) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            List<String> here = new ArrayList<>(path);
            here.add(entry.getKey());
            if (entry.getValue() instanceof Map<?, ?> nested && !nested.isEmpty()) {
                List<Step> deeper = new ArrayList<>(steps);
                deeper.add(new Step(map, entry.getKey()));
                lowest = lowestIn(cast(nested), here, deeper, essentialsToo, lowest, order);
                continue;
            }
            int rank = rank(here);
            int position = order[0]++;
            if ((rank == ESSENTIAL_RANK && !essentialsToo) || isMarker(entry.getKey())) {
                continue;
            }
            if (lowest == null || rank < lowest.rank() || (rank == lowest.rank() && position > lowest.order())) {
                lowest = new Candidate(rank, position, map, entry.getKey(), steps);
            }
        }
        return lowest;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static boolean isMarker(String key) {
        return TRUNCATED.equals(key) || DROPPED_KEYS.equals(key);
    }

    /**
     * Приоритет ключа по его пути: меньше — уступает раньше. Описания — первые (свободный текст);
     * в снимках состояния раньше конфигурация, потом прочие параметры; факты события; рядовые поля
     * разницы; последними — существенные поля чего угодно.
     */
    private static int rank(List<String> path) {
        if (path.stream().anyMatch(segment -> ESSENTIAL.matcher(segment).find())) {
            return ESSENTIAL_RANK;
        }
        if (path.stream().anyMatch("description"::equals)) {
            return 0;
        }
        String root = path.get(0);
        if (SNAPSHOTS.contains(root)) {
            return path.subList(1, path.size()).stream().anyMatch(segment -> BULK.matcher(segment).matches()) ? 1 : 2;
        }
        return "changes".equals(root) ? 4 : 3;
    }

    /** Произвольное значение после маскировки секретов (имя, введённое пользователем, и тому подобное). */
    public String sanitizeValue(Object value) {
        if (value == null) {
            return null;
        }
        Object sanitized = sanitizeValue(value, 1, AuditJournalDefaults.Sanitizer.MAX_STRING_LENGTH);
        return sanitized instanceof String text ? text : String.valueOf(sanitized);
    }

    /** true, если имя ключа похоже на секрет. Исключение — числа и флаги под счётным именем, см. {@link #isSecretValue}. */
    public boolean isSecretKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        String normalized = normalizeKey(key);
        // сведения о токене — не его значение: отпечаток и срок токента не маскируются
        if (TOKEN_FACT_NAME.matcher(normalized).find()) {
            return false;
        }
        boolean named = SECRET_KEY.matcher(normalized).find() || WHOLE_SECRET_NAME.matcher(lower).find();
        // ключ, который идентифицирует, и публичный ключ — не секрет, если об этом не говорит другое правило имени
        boolean identifier = IDENTIFIER_KEY_NAMES.contains(normalized) || PUBLIC_KEY_NAME.matcher(normalized).find();
        return named || (!identifier && SECRET_KEY_SUFFIX.matcher(key).find());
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
        return isSecretKey(key) && !(counterName(key) && Arrays.stream(values).allMatch(DefaultActivityDetailsSanitizer::literal));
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
                    && diff.values().stream().allMatch(DefaultActivityDetailsSanitizer::literal);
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

    private Map<String, Object> sanitizeMap(Map<?, ?> source, int depth, int stringLimit) {
        Map<String, Object> result = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (count++ >= AuditJournalDefaults.Sanitizer.MAX_KEYS) {
                result.put(TRUNCATED, true);
                break;
            }
            String key = String.valueOf(entry.getKey());
            // идентификаторы показанных записей — хвост списка: их больше, чем элементов в остальных списках
            if (SHOWN_IDS.equals(key) && entry.getValue() instanceof Iterable<?> ids && !isSecretEntry(key, ids)) {
                result.put(key, sanitizeList(ids, depth + 1, AuditJournalDefaults.Sanitizer.MAX_SHOWN_IDS, stringLimit));
                continue;
            }
            if (SHOWN_LISTS.equals(key) && entry.getValue() instanceof Map<?, ?> lists && !isSecretEntry(key, lists)) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> named : lists.entrySet()) {
                    copy.put(cut(String.valueOf(named.getKey()), 128), named.getValue() instanceof Iterable<?> ids
                            ? sanitizeList(ids, depth + 1, AuditJournalDefaults.Sanitizer.MAX_SHOWN_IDS, stringLimit)
                            : sanitizeValue(named.getValue(), depth + 1, stringLimit));
                }
                result.put(key, copy);
                continue;
            }
            result.put(cut(key, 128), isSecretEntry(key, entry.getValue()) ? "[redacted]"
                    : sanitizeValue(entry.getValue(), depth + 1, stringLimit));
        }
        return result;
    }

    private Object sanitizeValue(Object value, int depth, int stringLimit) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (depth > AuditJournalDefaults.Sanitizer.MAX_DEPTH) {
            return "[truncated]";
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeMap(map, depth, stringLimit);
        }
        if (value instanceof Iterable<?> iterable) {
            return sanitizeList(iterable, depth, AuditJournalDefaults.Details.MAX_ITEMS, stringLimit);
        }
        if (value.getClass().isArray()) {
            return sanitizeValue(Arrays.asList((Object[]) value), depth, stringLimit);
        }
        return cut(redactEmbeddedJson(String.valueOf(value), depth), stringLimit);
    }

    private List<Object> sanitizeList(Iterable<?> iterable, int depth, int limit, int stringLimit) {
        List<Object> result = new ArrayList<>();
        int count = 0;
        for (Object item : iterable) {
            if (count++ >= limit) {
                result.add("[truncated]");
                break;
            }
            result.add(sanitizeValue(item, depth + 1, stringLimit));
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
        for (int i = 0; i < text.length() && attempts < AuditJournalDefaults.Sanitizer.MAX_JSON_ATTEMPTS; i++) {
            if (text.charAt(i) != '{' && text.charAt(i) != '[') {
                continue;
            }
            attempts++;
            // значение, которое целиком является JSON, разбирается одним фрагментом, каким бы большим оно ни было
            boolean wholeValue = text.substring(0, i).isBlank();
            try (JsonParser parser = objectMapper.getFactory().createParser(wholeValue ? text.substring(i)
                    : text.substring(i, Math.min(text.length(), i + AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH)))) {
                JsonToken first = parser.nextToken();
                if (first != JsonToken.START_OBJECT && first != JsonToken.START_ARRAY) {
                    continue;
                }
                Object parsed = objectMapper.readValue(parser, Object.class);
                int end = i + (int) parser.currentLocation().getCharOffset();
                masked.append(redactPatterns(text.substring(plain, i)));
                masked.append(objectMapper.writeValueAsString(sanitizeValue(parsed, depth, AuditJournalDefaults.Sanitizer.MAX_STRING_LENGTH)));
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
        // целый блок закрытого ключа уже заменён редактором секретов: оставшийся — оборванный
        masked = UNTERMINATED_PRIVATE_KEY.matcher(masked).replaceAll("[redacted]");
        // схема учётных данных остаётся словом, уходит значение: "Token [redacted]"
        masked = CREDENTIAL_SCHEME.matcher(masked).replaceAll("$1[redacted]");
        masked = NAMED_SECRET_ASSIGNMENT.matcher(masked).replaceAll("[redacted]");
        return URL_PASSWORD.matcher(masked).replaceAll("$1[redacted]@");
    }

    private static String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
