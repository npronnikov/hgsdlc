package ru.hgd.sdlc.application.project.command;

import java.util.UUID;

public record UpdateProjectCommand(
        UUID projectId,
        String name,
        String repoUrl,
        String defaultBranch,
        Long resourceVersion
) {
}
