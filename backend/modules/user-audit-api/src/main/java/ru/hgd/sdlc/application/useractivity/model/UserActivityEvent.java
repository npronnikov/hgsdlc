package ru.hgd.sdlc.application.useractivity.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Контракт события журнала — то, что уходит в хранилище: в таблицу, в топик или в другой сервис.
 * Не зависит от способа записи: одна и та же запись пишется адаптером в базу и адаптером в Kafka,
 * а потребитель топика кладёт её в свою базу тем же адаптером. Получателю без доступа к продукту
 * хватает полей записи: кто и как вошёл ({@code session_id}, {@code auth_method}), с какого инстанса
 * пришло событие ({@code source_node}) и чем кончилось ({@code result}, {@code error_code},
 * {@code error_message}). В JSON поля названы в snake_case,
 * неизвестные поля читатель игнорирует — контракт можно дополнять, не ломая потребителей.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record UserActivityEvent(
        Integer schemaVersion,
        UUID id,
        Instant occurredAt,
        String userId,
        String usernameSnapshot,
        String eventType,
        String action,
        String entityType,
        String entityId,
        String entityTitle,
        UUID projectId,
        String result,
        String errorCode,
        String ip,
        String userAgent,
        String httpMethod,
        String httpPath,
        String requestId,
        Integer statusCode,
        String onBehalfOf,
        boolean scheduled,
        int coalesceCount,
        Map<String, Object> details,
        String sessionId,
        String authMethod,
        String sourceNode,
        String errorMessage) {

    /** Версия схемы, которую пишет этот экземпляр продукта. */
    public static final int SCHEMA_VERSION = 1;

    public UserActivityEvent {
        if (schemaVersion == null) {
            schemaVersion = SCHEMA_VERSION;
        }
        if (coalesceCount < 1) {
            coalesceCount = 1;
        }
        if (details == null || details.isEmpty()) {
            details = null;
        }
    }
}
