package ru.hgd.sdlc.application.project.command;

import java.util.List;
import java.util.UUID;

public record UpdateProjectCommand(
        UUID projectId,
        String name,
        String description,
        UUID teamId,
        UUID scmProviderId,
        Long resourceVersion,
        List<ProjectRepositoryCommand> repositories
) {
    public UpdateProjectCommand {
        repositories = repositories == null ? null : List.copyOf(repositories);
    }

    public UpdateProjectCommand(
            UUID projectId,
            String name,
            String description,
            UUID teamId,
            Long resourceVersion
    ) {
        this(projectId, name, description, teamId, null, resourceVersion, null);
    }

    public UpdateProjectCommand(
            UUID projectId,
            String name,
            String description,
            UUID teamId,
            Long resourceVersion,
            List<ProjectRepositoryCommand> repositories
    ) {
        this(projectId, name, description, teamId, null, resourceVersion, repositories);
    }
}
