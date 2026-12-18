package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** Model list reported by the agent session (ACP session/new models block) for the chat-mode selector. */
public record AssistantChatModels(List<Model> availableModels, String currentModelId) {

    public AssistantChatModels {
        availableModels = availableModels == null ? List.of() : availableModels;
    }

    // No live session yet (it spawns on the first turn): the selector shows its empty hint.
    public static AssistantChatModels empty() {
        return new AssistantChatModels(List.of(), null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Model(String modelId, String name, String description) {}
}
