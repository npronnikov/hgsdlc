package ru.hgd.sdlc.application.project.result;

import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProjectSummaryResult(
        UUID id,
        String name,
        String description,
        String repoUrl,
        String defaultBranch,
        UUID teamId,
        ProjectStatus status,
        UUID lastRunId,
        Instant updatedAt,
        long resourceVersion,
        List<ProjectRepositoryResult> repositories
) {
    public ProjectSummaryResult {
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
    }
}
