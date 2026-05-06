package ru.hgd.sdlc.application.catalog.rule.command;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public record SaveRuleCommand(
        String ruleId,
        String title,
        String description,
        String payloadRuleId,
        String codingAgent,
        String teamCode,
        String platformCode,
        List<String> tags,
        String ruleKind,
        String scope,
        String lifecycleStatus,
        String forkedFrom,
        String forkedBy,
        String sourceRef,
        String sourcePath,
        String ruleMarkdown,
        Boolean publish,
        Boolean release,
        String baseVersion,
        Long resourceVersion,
        User user
) {
}
