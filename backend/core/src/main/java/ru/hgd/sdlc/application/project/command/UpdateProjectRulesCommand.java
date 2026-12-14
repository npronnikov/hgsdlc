package ru.hgd.sdlc.application.project.command;

import java.util.UUID;

public record UpdateProjectRulesCommand(
        UUID projectId,
        String rulesBootstrapMarkdown,
        Long resourceVersion
) {
}
