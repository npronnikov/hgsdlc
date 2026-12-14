package ru.hgd.sdlc.application.project.command;

public record ProjectRepositoryCommand(
        String alias,
        String repoUrl,
        String defaultBranch
) {
}
