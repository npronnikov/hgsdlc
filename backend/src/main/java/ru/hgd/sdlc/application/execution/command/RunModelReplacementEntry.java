package ru.hgd.sdlc.application.execution.command;

public record RunModelReplacementEntry(
        String nodeId,
        String configuredModel,
        String effectiveModel
) {
}
