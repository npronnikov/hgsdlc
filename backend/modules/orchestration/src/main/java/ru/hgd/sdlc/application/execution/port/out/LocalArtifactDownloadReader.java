package ru.hgd.sdlc.application.execution.port.out;

import java.util.UUID;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;

@FunctionalInterface
public interface LocalArtifactDownloadReader {
    ArtifactDownload openDownload(UUID runId, UUID gateId, UUID artifactVersionId, long expectedGateVersion);
}
