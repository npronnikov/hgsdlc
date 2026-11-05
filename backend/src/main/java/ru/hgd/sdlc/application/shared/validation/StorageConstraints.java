package ru.hgd.sdlc.application.shared.validation;

import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;
import ru.hgd.sdlc.domain.shared.ValidationViolation.Location;

import java.util.Map;

/**
 * Переиспользуемые ограничения хранения для входных/нормализованных значений.
 * Семантика длины закреплена спекой: character-лимиты считаются в единицах
 * UTF-16 (Java {@link String#length()}). Сообщения
 * строятся только из имени поля и числа: отклонённое значение (в том числе
 * секретное) в message/params не попадает.
 */
public final class StorageConstraints {
    public static final String UNIT_CHARACTERS = "characters";
    public static final char NULL_CHAR = '\u0000';

    private StorageConstraints() {
    }

    /** Собирает JSON Pointer из сегментов с экранированием {@code ~0}/{@code ~1}. */
    public static String pointer(String... segments) {
        StringBuilder sb = new StringBuilder();
        for (String segment : segments) {
            sb.append('/').append(escapeSegment(segment));
        }
        return sb.toString();
    }

    public static String escapeSegment(String segment) {
        if (segment == null) {
            return "";
        }
        return segment.replace("~", "~0").replace("/", "~1");
    }

    public static void required(ViolationCollector collector, Location location, String path, String label) {
        collector.add(new ValidationViolation(
                ViolationCodes.REQUIRED, location, path, label + " is required", null));
    }

    /** UTF-16 длина строго больше max → max_length. Ровно max допустимо. */
    public static void maxLength(ViolationCollector collector, Location location, String path, String label,
                                 String value, int max) {
        if (value != null && value.length() > max) {
            collector.add(new ValidationViolation(ViolationCodes.MAX_LENGTH, location, path,
                    label + " must be at most " + max + " " + UNIT_CHARACTERS,
                    Map.of("max", max, "unit", UNIT_CHARACTERS)));
        }
    }

    public static void maxLengthBody(ViolationCollector collector, String path, String label, String value, int max) {
        maxLength(collector, Location.BODY, path, label, value, max);
    }

    /**
     * U+0000 внутри сохраняемого текста отклоняется до persistence (PostgreSQL
     * text/varchar его не принимает). Значение в сообщение не подставляется.
     */
    public static void noNullCharacter(ViolationCollector collector, Location location, String path, String label,
                                       String value) {
        if (value != null && value.indexOf(NULL_CHAR) >= 0) {
            collector.add(new ValidationViolation(ViolationCodes.INVALID_TEXT, location, path,
                    label + " must not contain the U+0000 character", null));
        }
    }

    public static void noNullCharacterBody(ViolationCollector collector, String path, String label, String value) {
        noNullCharacter(collector, Location.BODY, path, label, value);
    }

    /** invalid_type для query-параметра без collector (одиночные protocol-level отказы). */
    public static ValidationViolation invalidTypeQuery(String name, String expectedType) {
        String expected = expectedType == null || expectedType.isBlank() ? "the expected type" : expectedType;
        return new ValidationViolation(ViolationCodes.INVALID_TYPE, Location.QUERY,
                "/" + escapeSegment(name), name + " must be a valid " + expected,
                Map.of("expected_type", expected));
    }

    /** null-элемент внутри коллекции → required на /path/&lt;index&gt; (до immutable copy, иначе NPE=500). */
    public static void noNullElements(ViolationCollector collector, java.util.List<?> values, String path, String label) {
        if (values == null) {
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i) == null) {
                collector.add(new ValidationViolation(ViolationCodes.REQUIRED, Location.BODY,
                        path + "/" + i, label + " must not contain null elements", null));
            }
        }
    }

    /** null-ключ или null-значение в map → required на /path/&lt;key&gt; (до Map.copyOf, иначе NPE=500). */
    public static void noNullEntries(ViolationCollector collector, java.util.Map<?, ?> values, String path, String label) {
        if (values == null) {
            return;
        }
        values.forEach((key, value) -> {
            if (key == null) {
                collector.add(new ValidationViolation(ViolationCodes.REQUIRED, Location.BODY,
                        path, label + " must not contain null keys", null));
            } else if (value == null) {
                collector.add(new ValidationViolation(ViolationCodes.REQUIRED, Location.BODY,
                        path + "/" + escapeSegment(String.valueOf(key)),
                        label + " must not contain null values", null));
            }
        });
    }

    public static void invalidFormat(ViolationCollector collector, Location location, String path, String label,
                                     String safeReason) {
        String message = safeReason == null || safeReason.isBlank()
                ? label + " has invalid format"
                : label + " has invalid format: " + safeReason;
        collector.add(new ValidationViolation(ViolationCodes.INVALID_FORMAT, location, path, message, null));
    }
}
