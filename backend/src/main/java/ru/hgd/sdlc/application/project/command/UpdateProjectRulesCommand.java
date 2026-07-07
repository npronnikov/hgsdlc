package ru.hgd.sdlc.application.project.command;

import java.util.UUID;

public record UpdateProjectRulesCommand(
        UUID projectId,
        String rulesMarkdown,
        String rulesMaterializationPolicy,
        Long resourceVersion
) {
}
