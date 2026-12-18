package ru.hgd.sdlc.application.catalog.subagent.command;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public record SaveSubagentCommand(
        String subagentId,
        String name,
        String description,
        String payloadSubagentId,
        String codingAgent,
        String teamCode,
        String platformCode,
        List<String> tags,
        String scope,
        String lifecycleStatus,
        String forkedFrom,
        String forkedBy,
        String sourceRef,
        String sourcePath,
        String definitionContent,
        Boolean publish,
        Boolean release,
        String baseVersion,
        Long resourceVersion,
        User user
) {
}
