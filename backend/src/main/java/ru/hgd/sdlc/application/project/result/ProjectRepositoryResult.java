package ru.hgd.sdlc.application.project.result;

import java.util.UUID;

public record ProjectRepositoryResult(
        UUID id,
        String alias,
        String repoUrl,
        String defaultBranch,
        boolean primary
) {
}
