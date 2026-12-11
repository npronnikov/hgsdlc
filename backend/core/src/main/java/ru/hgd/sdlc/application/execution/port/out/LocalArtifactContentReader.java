package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;

import java.util.UUID;

public interface LocalArtifactContentReader {
    ArtifactContentResult readArtifact(UUID runId, UUID artifactVersionId);
}
