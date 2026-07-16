package ru.hgd.sdlc.application.project.command;

import java.util.List;
import java.util.UUID;

public record CreateProjectCommand(
        String name,
        String description,
        UUID teamId,
        UUID scmProviderId,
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
        this(name, description, teamId, null, List.of());
    }

    public CreateProjectCommand(
            String name,
            String description,
            UUID teamId,
            List<ProjectRepositoryCommand> repositories
    ) {
        this(name, description, teamId, null, repositories);
    }
}
