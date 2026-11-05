package ru.hgd.sdlc.domain.shared;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Неизменяемое доменное описание одного нарушения входных данных.
 * Не зависит от Spring/Jackson: wire-представление собирает REST-адаптер.
 *
 * <ul>
 *   <li>{@code code} — стабильный код правила из {@link ViolationCodes};</li>
 *   <li>{@code location} — откуда значение: тело запроса, query или header;</li>
 *   <li>{@code path} — JSON Pointer относительно входа location (wire-имена,
 *       экранирование {@code ~0}/{@code ~1}); у ошибки операции без поля — пустая строка;</li>
 *   <li>{@code message} — безопасная причина: без секретов, фрагментов входа, SQL;</li>
 *   <li>{@code params} — параметры локализации только из allowlist
 *       ({@code max}, {@code min}, {@code unit}, {@code expected_type}, {@code allowed_values});
 *       посторонние ключи отбрасываются, чтобы в ответ не попал rejected value.</li>
 * </ul>
 */
public record ValidationViolation(
        String code,
        Location location,
        String path,
        String message,
        Map<String, Object> params
) {
    /** Источник значения, вызвавшего нарушение. */
    public enum Location {
        BODY("body"),
        QUERY("query"),
        HEADER("header");

        private final String wireName;

        Location(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    /** Allowlist ключей params: ограничения, типы и безопасные перечисления. */
    public static final Set<String> PARAM_KEYS = Set.of("max", "min", "unit", "expected_type", "allowed_values");

    public ValidationViolation {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(location, "location");
        path = path == null ? "" : path;
        Objects.requireNonNull(message, "message");
        Map<String, Object> safe = new LinkedHashMap<>();
        if (params != null) {
            for (Map.Entry<String, Object> entry : params.entrySet()) {
                if (PARAM_KEYS.contains(entry.getKey()) && entry.getValue() != null) {
                    safe.put(entry.getKey(), entry.getValue());
                }
            }
        }
        params = Collections.unmodifiableMap(safe);
    }

    public static ValidationViolation body(String code, String path, String message) {
        return body(code, path, message, null);
    }

    public static ValidationViolation body(String code, String path, String message, Map<String, Object> params) {
        return new ValidationViolation(code, Location.BODY, path, message, params);
    }

    public static ValidationViolation query(String code, String path, String message) {
        return new ValidationViolation(code, Location.QUERY, path, message, null);
    }

    public static ValidationViolation header(String code, String path, String message) {
        return new ValidationViolation(code, Location.HEADER, path, message, null);
    }
}
