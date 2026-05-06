package ru.hgd.sdlc.application.catalog.rule.command;

import ru.hgd.sdlc.domain.auth.User;

public record DeleteRuleDraftCommand(
        String ruleId,
        String version,
        User user
) {
}
