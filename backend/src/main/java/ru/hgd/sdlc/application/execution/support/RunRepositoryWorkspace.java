package ru.hgd.sdlc.application.execution.support;

import java.nio.file.Path;
import java.util.UUID;

public record RunRepositoryWorkspace(
        UUID runId,
        String alias,
        Path root,
        String repoUrl,
        String targetBranch,
        String workBranch,
        String baseHeadSha,
        boolean primary
) {
}
