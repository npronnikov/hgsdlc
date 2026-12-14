package ru.hgd.sdlc.application.catalog.skill.command;

import ru.hgd.sdlc.domain.auth.User;

public record RequestSkillDeprecationCommand(
        String skillId,
        User user
) {
}
