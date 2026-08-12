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
        @JsonProperty("entity_ids") List<EntityId> entityIds
) {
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
