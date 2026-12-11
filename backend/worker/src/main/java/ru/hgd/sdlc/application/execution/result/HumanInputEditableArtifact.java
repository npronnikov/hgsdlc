package ru.hgd.sdlc.application.execution.result;

public record HumanInputEditableArtifact(
        String artifactKey,
        String path,
        String scope,
        boolean required,
        String sourceNodeId,
        String sourcePath,
        String sourceArtifactVersionId
) {}
