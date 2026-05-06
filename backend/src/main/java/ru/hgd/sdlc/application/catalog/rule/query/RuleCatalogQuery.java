package ru.hgd.sdlc.application.catalog.rule.query;

public record RuleCatalogQuery(
        String cursor,
        Integer limit,
        String search,
        String codingAgent,
        String teamCode,
        String platformCode,
        String ruleKind,
        String scope,
        String lifecycleStatus,
        String tag,
        String status,
        String version,
        Boolean hasDescription
) {
}
