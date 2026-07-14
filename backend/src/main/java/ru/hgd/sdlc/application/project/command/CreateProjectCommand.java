package ru.hgd.sdlc.application.project.command;

import java.util.List;
import java.util.UUID;

public record CreateProjectCommand(
        String name,
        String description,
        UUID teamId,
        List<ProjectRepositoryCommand> repositories
) {
    public CreateProjectCommand {
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
    }

    public CreateProjectCommand(
            String name,
            String description,
            UUID teamId
    ) {
        this(name, description, teamId, List.of());
    }
}
