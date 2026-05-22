package ru.hgd.sdlc.application.catalog.workflow.command;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public record SaveFlowCommand(
        String flowId,
        String payloadFlowId,
        String codingAgent,
        String teamCode,
        String platformCode,
        List<String> tags,
        String flowKind,
        String riskLevel,
        String scope,
        String lifecycleStatus,
        String forkedFrom,
        String forkedBy,
        String sourceRef,
        String sourcePath,
        String flowYaml,
        Boolean publish,
        Boolean release,
        String baseVersion,
        Long resourceVersion,
        User user
) {
}
