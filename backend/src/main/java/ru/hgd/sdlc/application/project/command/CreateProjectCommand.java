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
        // V12: List.copyOf бросил бы NPE на [null] ещё до сервиса — сохраняем
        // неизменяемый view, а null-элементы отклоняет ProjectService с индексом.
        repositories = repositories == null
                ? List.of()
                : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(repositories));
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
