package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;

public record RunModelPreflightCommand(
        UUID projectId,
        String flowCanonicalName,
        String selectedModel,
        boolean debugMode
) {
    public RunModelPreflightCommand(UUID projectId, String flowCanonicalName, String selectedModel) {
        this(projectId, flowCanonicalName, selectedModel, false);
    }
}
