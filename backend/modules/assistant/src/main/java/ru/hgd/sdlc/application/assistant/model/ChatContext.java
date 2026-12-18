package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

// In application layer (not domain): ArchUnit forbids com.fasterxml imports in domain.
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChatContext(
        @JsonProperty("message") String message,
        @JsonProperty("ui") UiContext ui,
        @JsonProperty("entity_ids") List<EntityId> entityIds,
        @JsonProperty("changes") List<ChatChange> changes,
        @JsonProperty("model") String model
) {
    // Null-safe defaults: missing "changes" on the wire (legacy callers) parses to an
    // empty list; a blank model reads as "agent default" (no per-turn selection).
    public ChatContext {
        changes = changes == null ? List.of() : changes;
        model = model == null || model.isBlank() ? null : model.trim();
    }

    // Backward-compatible ctors (existing call sites/tests predate the later fields).
    public ChatContext(String message, UiContext ui, List<EntityId> entityIds, List<ChatChange> changes) {
        this(message, ui, entityIds, changes, null);
    }

    public ChatContext(String message, UiContext ui, List<EntityId> entityIds) {
        this(message, ui, entityIds, List.of(), null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UiContext(
            @JsonProperty("screen") AssistantScreen screen,
            @JsonProperty("route") String route,
            @JsonProperty("mode") String mode,
            @JsonProperty("tab") String tab
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EntityId(
            @JsonProperty("type") String type,
            @JsonProperty("id") String id
    ) {}
}
