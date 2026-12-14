package ru.hgd.sdlc.application.execution.command;

/**
 * Приложенный пользователем файл запуска. Явные @JsonProperty: имя поля не должно
 * зависеть от naming-policy маппера (глобальный snake_case у REST vs сырой
 * ObjectMapper в юнит-тестах и хранилище профилей запуска).
 */
public record UserFilePayload(
        @com.fasterxml.jackson.annotation.JsonProperty("name") String name,
        @com.fasterxml.jackson.annotation.JsonProperty("content_base64") String contentBase64
) {}
