package ru.hgd.sdlc.application.project.command;

public record CreateProjectCommand(
        String name,
        String description,
        String repoUrl,
        String defaultBranch
) {
}
