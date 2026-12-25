package ru.hgd.sdlc.application.useractivity.service;

import java.util.Map;

/**
 * Маскировка секретов и пользовательского содержимого в колонках журнала действий; реализация живёт
 * в модуле журнала.
 */
public interface ActivityDetailsSanitizer {

    /** Сведения события после маскировки — JSON для details_json. */
    String toJson(Map<String, Object> details);

    /** Произвольное значение после маскировки секретов (имя, введённое пользователем, и тому подобное). */
    String sanitizeValue(Object value);

    boolean isSecretKey(String key);

    boolean isSecretValue(String key, String... values);
}
