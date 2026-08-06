package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Flat assistant page-context DTO. One type, the user message lives inside it.
 * Lives in {@code application.assistant.model} (NOT domain) because ArchUnit
 * forbids {@code com.fasterxml} imports in the domain layer.
 *
 * <p>{@code changes} ships empty in v1 (no frontend dirty-state bridge yet);
 * the shape is present so the builder can redact-and-inline it the moment a
 * bridge exists.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatContext(
        @JsonProperty("message") String message,
        @JsonProperty("ui") UiContext ui,
        @JsonProperty("entity_ids") List<EntityId> entityIds,
        @JsonProperty("changes") List<EntityChange> changes
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UiContext(
            @JsonProperty("screen") AssistantScreen screen,
            @JsonProperty("route") String route,
            @JsonProperty("mode") String mode,
            @JsonProperty("tab") String tab,
            @JsonProperty("modal") ModalContext modal
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ModalContext(
            @JsonProperty("type") String type,
            @JsonProperty("entity_id") String entityId
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EntityId(
            @JsonProperty("type") String type,
            @JsonProperty("id") String id,
            @JsonProperty("version") Integer version
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EntityChange(
            @JsonProperty("entity") EntityId entity,
            @JsonProperty("base_version") Integer baseVersion,
            @JsonProperty("changes") JsonNode changes,
            @JsonProperty("dirty_fields") List<String> dirtyFields,
            @JsonProperty("valid") Boolean valid
    ) {}
}
