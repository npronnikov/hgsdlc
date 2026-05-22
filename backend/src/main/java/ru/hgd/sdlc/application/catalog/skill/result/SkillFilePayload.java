package ru.hgd.sdlc.application.catalog.skill.result;

public record SkillFilePayload(
        String path,
        String textContent,
        Boolean executable
) {
}
