package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface RunOwnerDataQueryUseCase {
    ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId, User user, String authorization);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user,
            String authorization);
}
