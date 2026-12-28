package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;

import java.math.BigDecimal;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.UUID;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Идентификаторы и режимы, которые запрос назвал в теле. Совет тела читает их из разобранного
 * конвертером аргумента контроллера (проверка тела в этот момент ещё не прошла), перехватчик — из
 * атрибута запроса, когда пишет событие. В журнал попадают только значения полей с именами идентификаторов
 * ({@code id}, {@code …_id}, {@code …_canonical_name}) и режимов запуска: тексты, файлы
 * и секреты тела журнал не читает.
 * Значения не копируются — поля читаются по одному.
 */
public final class ActivityRequestFacts {

    /** Режимы, которыми запрос запуска задаёт поведение выполнения: факты выбора, а не содержимое. */
    private static final List<String> MODES = List.of(
            "publish_mode", "gate_mode", "ai_session_mode", "debug_mode", "launch_source", "trigger_source");
    /** Знаки идентификатора: буквы, цифры и разделители идентификаторов продукта; всё прочее — уже текст. */
    private static final String IDENTIFIER_SIGNS = "-_.:@/";
    /** Имена полей тела: буквы, цифры, подчёркивание и точка — иначе поле вводит клиент произвольным текстом. */
    private static final Pattern KEY = Pattern.compile("[a-z0-9_.]{1,64}");
    /** Известные идентификаторы читаются первыми: поля-заполнители клиента их не вытеснят. */
    private static final List<String> FIRST = List.of(
            "project_id", "run_id", "flow_id", "flow_canonical_name", "schedule_id", "team_id", "parent_id", "id");

    private static final String ATTRIBUTE = ActivityRequestFacts.class.getName() + ".facts";

    private ActivityRequestFacts() {
    }

    /** Запоминает в запросе идентификаторы и режимы, прочитанные из тела; пустые не запоминает. */
    public static void remember(HttpServletRequest request, Map<String, Object> facts) {
        if (facts != null && !facts.isEmpty()) {
            request.setAttribute(ATTRIBUTE, Collections.unmodifiableMap(new LinkedHashMap<>(facts)));
        }
    }

    /** Запомненные советом тела идентификаторы и режимы; пусто, если тело их не называло. */
    public static Map<String, Object> of(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof Map<?, ?> facts ? cast(facts) : Map.of();
    }

    /**
     * Идентификаторы и режимы тела: словарь, имя поля приведено к змеиной записи; пусто, если их нет.
     * Известные идентификаторы (`project_id`, `run_id`, …) выбираются раньше остальных, чтобы поля-заполнители
     * клиента не вытеснили их пределом числа фактов. Значения читаются лениво: у объекта-бина акцессор
     * вызывается только для отобранного по имени поля.
     */
    public static Map<String, Object> read(Object body) {
        Map<String, Object> facts = new LinkedHashMap<>();
        if (body == null) {
            return facts;
        }
        try {
            Map<String, Object> candidates = new LinkedHashMap<>();
            if (body instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    candidate(candidates, String.valueOf(entry.getKey()), entry.getValue());
                }
            } else if (body instanceof JsonNode node && node.isObject()) {
                node.fields().forEachRemaining(entry -> candidate(candidates, entry.getKey(), entry.getValue()));
            } else if (body.getClass().isRecord()) {
                for (RecordComponent component : body.getClass().getRecordComponents()) {
                    Method accessor = component.getAccessor();
                    if (accessor.trySetAccessible()) {
                        candidate(candidates, jsonName(component.getAnnotation(JsonProperty.class), component.getName()),
                                accessor.invoke(body));
                    }
                }
            } else {
                for (Method method : body.getClass().getMethods()) {
                    if (method.getParameterCount() != 0 || method.getReturnType() == void.class) {

                        continue;
                    }
                    String name = propertyName(method.getName());
                    if (name != null) {
                        // имя отбирается до вызова акцессора: посторонний геттер тела журнал не читает
                        String field = jsonName(method.getAnnotation(JsonProperty.class), name);
                        if (wanted(snakeCase(field)) && method.trySetAccessible()) {
                            candidate(candidates, field, method.invoke(body));
                        }
                    }
                }
            }
            for (String key : FIRST) {
                Object value = candidates.get(key);
                if (value != null) {
                    put(facts, key, value);
                }
            }
            for (Map.Entry<String, Object> entry : candidates.entrySet()) {
                if (!FIRST.contains(entry.getKey())) {
                    put(facts, entry.getKey(), entry.getValue());
                }
            }
        } catch (ReflectiveOperationException | RuntimeException unreadable) {
            // тело не разобрано отражением: событие запишется без его идентификаторов
        }
        return facts;
    }

    /** Поле-кандидат: имя уже проверено и приведено к змеиной записи. */
    private static void candidate(Map<String, Object> candidates, String rawName, Object value) {
        if (rawName == null || candidates.size() >= AuditJournalDefaults.Details.MAX_CANDIDATES) {
            return;
        }
        String name = snakeCase(rawName.strip());
        if (wanted(name)) {
            candidates.put(name, value);
        }
    }

    /** Поле с именем идентификатора или режима и с именем из допустимых знаков. */
    private static boolean wanted(String name) {
        return KEY.matcher(name).matches() && (isIdentifier(name) || MODES.contains(name));
    }

    /** UUID из текста пути, тела или ответа; null — пусто или не идентификатор. */
    static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    /**
     * Идентификатор в канонической записи: разбор UUID снисходителен («1-1-1-1-1» читается как номер),
     * а такой текст идентификатором не был; в журнал и в индекс ссылок идёт только каноническая форма.
     */
    static String canonicalUuid(String value) {
        UUID id = uuid(value);
        return id != null && id.toString().equalsIgnoreCase(value) ? id.toString() : null;
    }

    private static Map<String, Object> cast(Map<?, ?> facts) {
        return (Map<String, Object>) facts;
    }

    private static void put(Map<String, Object> facts, String name, Object value) {
        if (facts.size() >= AuditJournalDefaults.Details.MAX_FACTS) {
            return;
        }
        boolean mode = MODES.contains(name);
        Object fact = name.endsWith("_ids") ? identifiers(value) : scalar(value, mode);
        if (fact != null) {
            facts.put(name, fact);
        }
    }

    /** {@code id}, {@code …_id}, {@code …_ids}, {@code …_uuid} и каноническое имя записи — то, чем сущность называют. */
    private static boolean isIdentifier(String name) {
        return name.equals("id") || name.endsWith("_id") || name.endsWith("_ids") || name.endsWith("_uuid")
                || name.endsWith("_canonical_name");
    }

    /**
     * Идентификатор ли текст целиком: не пуст, без пробелов и управляющих знаков, из букв, цифр
     * и разделителей идентификаторов продукта. Так решают и факты тела, и параметры, которые контроллер
     * передаёт журналу из разобранного тела (экран, модель, ключ контекста): всё прочее — текст, его журнал не хранит.
     */
    static boolean isIdentifierText(String text) {
        return text != null && !text.isBlank() && text.length() <= AuditJournalDefaults.Details.MAX_VALUE_LENGTH && text.equals(text.strip())
                && text.chars().noneMatch(sign -> Character.isISOControl(sign) || !identifierSign(sign));
    }

    /** Скаляр поля: идентификатор — слово из знаков идентификатора (не логическое значение); режим — любой скаляр. */
    private static Object scalar(Object value, boolean mode) {
        if (value instanceof JsonNode node) {
            return node.isBoolean() ? scalar(node.booleanValue(), mode) : node.isNumber() ? scalar(node.numberValue(), mode)
                    : node.isTextual() ? scalar(node.textValue(), mode) : null;
        }
        if (value instanceof String text) {
            return isIdentifierText(text) ? text : null;
        }
        if (value instanceof UUID uuid) {
            return uuid.toString();
        }
        if (value instanceof Boolean flag) {
            // логическое значение имеет смысл только у режима; логическое под именем идентификатора — не идентификатор
            return mode ? flag : null;
        }
        if (value instanceof Number number) {
            // число — только целое и в пределах длинного целого: длиннее клиент шлёт не идентификатор
            try {
                return scalar(Long.toString(new BigDecimal(number.toString()).longValueExact()), mode);
            } catch (RuntimeException notAnInteger) {
                return null;
            }
        }
        if (value instanceof Enum<?> constant) {
            return scalar(constant.name(), mode);
        }
        return null;
    }

    private static boolean identifierSign(int sign) {
        char character = (char) sign;
        return Character.isLetterOrDigit(sign) || IDENTIFIER_SIGNS.indexOf(character) >= 0;
    }

    private static List<String> identifiers(Object value) {
        Iterable<?> items;
        if (value instanceof JsonNode node) {
            if (!node.isArray()) {
                return null;
            }
            items = node;
        } else if (value instanceof Iterable<?> iterable) {
            items = iterable;
        } else {
            return null;
        }
        List<String> ids = new ArrayList<>();
        for (Object item : items) {
            if (ids.size() >= AuditJournalDefaults.Details.MAX_ITEMS) {
                break;
            }
            if (scalar(item, false) instanceof String id) {
                ids.add(id);
            }
        }
        return ids.isEmpty() ? null : List.copyOf(ids);
    }

    private static String jsonName(JsonProperty property, String fallback) {
        return property != null && !property.value().isBlank() ? property.value() : fallback;
    }

    /** Имя свойства по акцессору без префикса; {@code null} — метод не акцессор свойства. */
    private static String propertyName(String methodName) {
        if (methodName.startsWith("get") && methodName.length() > 3 && Character.isUpperCase(methodName.charAt(3))) {
            return methodName.substring(3);
        }
        if (methodName.startsWith("is") && methodName.length() > 2 && Character.isUpperCase(methodName.charAt(2))) {
            return methodName.substring(2);
        }
        return null;
    }

    /** {@code flowCanonicalName} → {@code flow_canonical_name}: тело приходит и с именами поля, и с {@code @JsonProperty}. */
    /** {@code base_version} → {@code baseVersion}: имя поля тела названо как в Java. */
    static String camelCase(String field) {
        StringBuilder name = new StringBuilder();
        boolean upper = false;
        for (char letter : field.toCharArray()) {
            if (letter == '_') {
                upper = true;
            } else {
                name.append(upper ? Character.toUpperCase(letter) : letter);
                upper = false;
            }
        }
        return name.toString();
    }

    static String snakeCase(String name) {
        StringBuilder snake = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char letter = name.charAt(i);
            if (Character.isUpperCase(letter)) {
                if (i > 0 && !Character.isUpperCase(name.charAt(i - 1)) && snake.charAt(snake.length() - 1) != '_') {
                    snake.append('_');
                }
                snake.append(Character.toLowerCase(letter));
            } else {
                snake.append(letter);
            }
        }
        return snake.toString();
    }
}
