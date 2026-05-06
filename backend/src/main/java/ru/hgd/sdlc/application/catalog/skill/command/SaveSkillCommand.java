package ru.hgd.sdlc.application.catalog.skill.command;

import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public record SaveSkillCommand(
        String skillId,
        String name,
        String description,
        String payloadSkillId,
        String codingAgent,
        String teamCode,
        String platformCode,
        List<String> tags,
        String skillKind,
        String scope,
        String lifecycleStatus,
        String forkedFrom,
        String forkedBy,
        String sourceRef,
        String sourcePath,
        List<SkillFilePayload> files,
        Boolean publish,
        Boolean release,
        String baseVersion,
        Long resourceVersion,
        User user
) {
}
