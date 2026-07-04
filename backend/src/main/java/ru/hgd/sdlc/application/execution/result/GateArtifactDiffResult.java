package ru.hgd.sdlc.application.execution.result;

public record GateArtifactDiffResult(
        String artifactKey,
        String originalContent,
        String modifiedContent,
        boolean binary,
        boolean tooLarge
) {}
