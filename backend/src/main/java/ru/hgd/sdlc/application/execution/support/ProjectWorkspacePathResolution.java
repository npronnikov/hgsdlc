package ru.hgd.sdlc.application.execution.support;

import java.nio.file.Path;

public record ProjectWorkspacePathResolution(
        String originalPath,
        String workspacePath,
        String repoSlug,
        Path repoRoot,
        String repoRelativePath,
        Path absolutePath,
        boolean explicitRepoPrefix,
        boolean glob
) {
}
