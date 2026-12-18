package ru.hgd.sdlc.application.execution.support;

import java.util.List;
import java.util.UUID;

/** Serialized checkpoint identity shared by Gate admission and worker restoration. */
public record RevisitCheckpoint(UUID executionId, long version, String targetNodeId,
        String preAttemptSha, String checkpointRef, List<RepositoryCheckpoint> repositories) {
    public RevisitCheckpoint { repositories = List.copyOf(repositories); }

    public record RepositoryCheckpoint(String alias, String commitSha, String checkpointRef, String projectRoot) {}
}
