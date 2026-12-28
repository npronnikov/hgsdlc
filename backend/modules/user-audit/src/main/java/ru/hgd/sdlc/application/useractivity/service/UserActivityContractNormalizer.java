package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;

import java.util.List;
import java.util.Map;

/**
 * Проверка события, пришедшего по контракту (топик). Событие уже сформировано записью по HTTP: фабрика
 * события очистила, замаскировала и усекла каждый столбец, и читатель берёт его как есть — что оба пути
 * дают одну и ту же строку, проверяет {@code UserActivityKafkaJdbcEquivalenceTest} на настоящих базе
 * и брокере. Читатель лишь проверяет, что событие годно для таблицы: усечено по ширине колонок
 * и замаскировано. Неподходящее уходит в карантин с кодом причины: усечь или замаскировать чужое событие
 * читатель не может, не зная, где в нём граница между секретом и содержанием. Версию проверяет заголовок
 * записи, обязательные поля и допустимые значения — {@link UserActivityEventJson#read}.
 */
public final class UserActivityContractNormalizer {

    private static final String NOT_NORMALIZED = "user_activity_event_not_normalized: ";
    /** Исполнитель запроса по API-ключу — {@code api_key:<имя ключа>}: запись маскирует имя, приставка остаётся. */
    private static final String API_KEY_EXECUTOR = "api_key:";
    /** Чем маскировщик заменяет секрет. */
    private static final String MASK = "[redacted]";

    private UserActivityContractNormalizer() {
    }

    /** Событие, готовое к записи как есть; иначе — {@link IllegalArgumentException} с именем поля в тексте. */
    public static UserActivityEvent requireStorable(UserActivityEvent event, ActivityDetailsSanitizer sanitizer) {
        fits(event.userId(), "user_id", 128);
        fits(event.usernameSnapshot(), "username_snapshot", 128);
        fits(event.action(), "action", 128);
        fits(event.entityType(), "entity_type", 64);
        fits(event.entityId(), "entity_id", 128);
        fits(event.entityTitle(), "entity_title", 255);
        fits(event.errorCode(), "error_code", 128);
        fits(event.ip(), "ip", 64);
        fits(event.userAgent(), "user_agent", 512);
        fits(event.httpMethod(), "http_method", 8);
        fits(event.httpPath(), "http_path", 512);
        fits(event.requestId(), "request_id", 64);
        fits(event.onBehalfOf(), "on_behalf_of", 128);
        fits(event.sessionId(), "session_id", 64);
        fits(event.authMethod(), "auth_method", 16);
        fits(event.sourceNode(), "source_node", 128);
        // текст ошибки журнал не хранит: у события есть только стабильный код
        if (event.errorMessage() != null) {
            throw notNormalized("error_message");
        }
        // текст, который вводит клиент, запись маскирует до усечения: повторная маскировка готового значения ничего не меняет
        masked(sanitizer, event.entityId(), "entity_id");
        masked(sanitizer, event.entityTitle(), "entity_title");
        masked(sanitizer, event.userAgent(), "user_agent");
        masked(sanitizer, event.httpPath(), "http_path");
        String executor = event.onBehalfOf();
        masked(sanitizer, executor != null && executor.startsWith(API_KEY_EXECUTOR)
                ? executor.substring(API_KEY_EXECUTOR.length()) : executor, "on_behalf_of");
        Map<String, Object> details = event.details();
        if (details != null) {
            // повторять маскировку сведений нельзя: она режет по пределам и второй раз меняет даже готовое событие.
            // Поэтому сведения обходятся: под именем секрета — только маска, остальной текст секретов не содержит
            String json = UserActivityEventJson.writeDetails(details);
            if (json.length() > AuditJournalDefaults.Sanitizer.MAX_JSON_LENGTH) {
                throw notNormalized("details");
            }
            maskedDetails(sanitizer, details, null);
        }
        return event;
    }

    private static void maskedDetails(ActivityDetailsSanitizer sanitizer, Object value, String key) {
        if (value instanceof Map<?, ?> section) {
            section.forEach((name, item) -> maskedDetails(sanitizer, item, String.valueOf(name)));
        } else if (value instanceof List<?> items) {
            items.forEach(item -> maskedDetails(sanitizer, item, null));
        } else if (value != null && !MASK.equals(value)) {
            // счётчики и флаги под счётным именем секретом не являются — их маскировщик оставляет как есть
            String text = String.valueOf(value);
            if (sanitizer.isSecretValue(key, text)
                    || value instanceof String && !text.equals(sanitizer.sanitizeValue(text))) {
                throw notNormalized("details");
            }
        }
    }

    private static void fits(String value, String field, int width) {
        if (value != null && value.length() > width) {
            throw notNormalized(field);
        }
    }

    private static void masked(ActivityDetailsSanitizer sanitizer, String value, String field) {
        if (value != null && !value.equals(sanitizer.sanitizeValue(value))) {
            throw notNormalized(field);
        }
    }

    private static IllegalArgumentException notNormalized(String field) {
        return new IllegalArgumentException(NOT_NORMALIZED + field);
    }
}
