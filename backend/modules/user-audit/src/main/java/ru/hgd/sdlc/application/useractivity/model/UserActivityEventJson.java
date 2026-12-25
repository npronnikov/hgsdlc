package ru.hgd.sdlc.application.useractivity.model;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.Map;

/**
 * JSON контракта события. Свой объектный маппер, а не общий: формат записи в топике не должен
 * зависеть от настроек сериализации REST. Писатель и читатель пользуются одними и теми же
 * методами, поэтому формат совпадает у адаптера записи и адаптера чтения.
 */
public final class UserActivityEventJson {

    private static final TypeReference<Map<String, Object>> DETAILS_TYPE = new TypeReference<>() {
    };

    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private UserActivityEventJson() {
    }

    public static String write(UserActivityEvent event) {
        try {
            return MAPPER.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("user_activity_event_not_serializable id=" + event.id(), ex);
        }
    }

    /**
     * Читает событие из JSON. Бросает {@link IllegalArgumentException}, если запись не является
     * событием контракта: нет обязательных полей или типы вне известных перечислений — такую
     * запись в таблицу класть нельзя, иначе строки перестанут читаться.
     */
    public static UserActivityEvent read(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("user_activity_event_empty");
        }
        UserActivityEvent event;
        try {
            event = MAPPER.readValue(json, UserActivityEvent.class);
        } catch (JsonProcessingException ex) {
            // текст разбора приводит значение, которое не разобралось: событие — содержимое журнала,
            // в журнал приложения попадают только тип и место поля
            throw new IllegalArgumentException("user_activity_event_malformed: " + ex.getOriginalMessage()
                    .replaceAll("\"[^\"]*\"", "\"…\""), ex);
        }
        require(event.id() != null, "id");
        require(event.occurredAt() != null, "occurred_at");
        require(event.userId() != null && !event.userId().isBlank(), "user_id");
        require(event.eventType() != null, "event_type");
        require(event.action() != null, "action");
        require(event.result() != null, "result");
        requireKnown(UserActivityType.class, event.eventType(), "event_type");
        requireKnown(ActivityResult.class, event.result(), "result");
        return event;
    }

    /** Неизвестное имя перечисления — свой код причины: в карантине видно, что поле было, но вне контракта. */
    private static void requireKnown(Class<? extends Enum<?>> type, String name, String field) {
        if (!isKnown(type, name)) {
            throw new IllegalArgumentException("user_activity_event_unknown_value: " + field);
        }
    }

    /** Детали события из JSON-строки таблицы; null — если деталей нет. */
    public static Map<String, Object> readDetails(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> details = MAPPER.readValue(json, DETAILS_TYPE);
            return details == null || details.isEmpty() ? null : details;
        } catch (JsonProcessingException ex) {
            // срок хранения журнала дольше жизни формата: нечитаемое не теряем, а помечаем
            return Map.of("_unparseable", json);
        }
    }

    /** JSON-строка для колонки details_json; null — если деталей нет. */
    public static String writeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(details);
        } catch (JsonProcessingException ex) {
            return "{\"_unserializable\":true}";
        }
    }

    /** Имя должно быть одним из перечисления: иначе строка таблицы перестанет читаться. */
    private static boolean isKnown(Class<? extends Enum<?>> type, String name) {
        for (Enum<?> constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static void require(boolean condition, String field) {
        if (!condition) {
            throw new IllegalArgumentException("user_activity_event_missing_field: " + field);
        }
    }
}
