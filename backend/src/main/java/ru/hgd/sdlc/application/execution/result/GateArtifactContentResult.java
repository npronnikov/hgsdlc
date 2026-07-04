package ru.hgd.sdlc.application.execution.result;

public record GateArtifactContentResult(
        String artifactKey,
        String content,
        String contentHash,
        String language,
        boolean binary,
        boolean tooLarge
) {}
