package ru.hgd.sdlc.application.project.result;

import ru.hgd.sdlc.domain.project.ProjectRulesMaterializationPolicy;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.UUID;

public record ProjectResult(
        UUID id,
        String name,
        String description,
        String repoUrl,
        String defaultBranch,
        UUID teamId,
        String rulesMarkdown,
        ProjectRulesMaterializationPolicy rulesMaterializationPolicy,
        ProjectStatus status,
        UUID lastRunId,
        Instant createdAt,
        Instant updatedAt,
        long resourceVersion
) {
}
