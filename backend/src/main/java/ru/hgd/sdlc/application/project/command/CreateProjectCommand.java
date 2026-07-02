package ru.hgd.sdlc.application.project.command;

import java.util.UUID;

public record CreateProjectCommand(
        String name,
        String description,
        String repoUrl,
        String defaultBranch,
        UUID teamId
) {
}
