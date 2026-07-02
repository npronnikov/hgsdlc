package ru.hgd.sdlc.application.project.command;

import java.util.UUID;

public record UpdateProjectCommand(
        UUID projectId,
        String name,
        String description,
        String repoUrl,
        String defaultBranch,
        UUID teamId,
        Long resourceVersion
) {
}
