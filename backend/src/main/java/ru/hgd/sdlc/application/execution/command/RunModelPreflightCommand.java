package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;

public record RunModelPreflightCommand(
        UUID projectId,
        String flowCanonicalName,
        String selectedModel
) {
}
