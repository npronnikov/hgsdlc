package ru.hgd.sdlc.application.catalog.rule.command;

import ru.hgd.sdlc.domain.auth.User;

public record RequestRuleDeprecationCommand(
        String ruleId,
        User user
) {
}
