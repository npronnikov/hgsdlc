package ru.hgd.sdlc.application.catalog.skill.command;

import ru.hgd.sdlc.domain.auth.User;

public record RejectSkillPublicationCommand(
        String skillId,
        String version,
        User user
) {
}
