package ru.hgd.sdlc.application.project.result;

import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProjectResult(
        UUID id,
        String name,
        String description,
        UUID teamId,
        UUID scmProviderId,
        String rulesBootstrapMarkdown,
        ProjectStatus status,
        UUID lastRunId,
        Instant createdAt,
        Instant updatedAt,
        long resourceVersion,
        String benchTasksDir,
        List<ProjectRepositoryResult> repositories
) {
    public ProjectResult {
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
    }
}
