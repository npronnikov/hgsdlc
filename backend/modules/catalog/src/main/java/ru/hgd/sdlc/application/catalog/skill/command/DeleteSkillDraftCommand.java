package ru.hgd.sdlc.application.catalog.skill.command;

import ru.hgd.sdlc.domain.auth.User;

public record DeleteSkillDraftCommand(
        String skillId,
        String version,
        User user
) {
}
