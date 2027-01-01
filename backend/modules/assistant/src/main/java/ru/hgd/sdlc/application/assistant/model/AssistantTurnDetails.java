package ru.hgd.sdlc.application.assistant.model;

import java.util.List;

/** Only published workspace materials and ACP tool kinds/statuses. No arguments, thought traces or credentials. */
public record AssistantTurnDetails(List<String> files, List<String> tools, Long inputTokens, Long outputTokens) {
    public AssistantTurnDetails {
        files = files == null ? List.of() : List.copyOf(files);
        tools = tools == null ? List.of() : List.copyOf(tools);
    }
}
