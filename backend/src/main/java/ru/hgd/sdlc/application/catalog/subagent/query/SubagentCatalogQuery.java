package ru.hgd.sdlc.application.catalog.subagent.query;

public record SubagentCatalogQuery(
        String cursor,
        Integer limit,
        String search,
        String codingAgent,
        String status,
        String teamCode,
        String scope,
        String platformCode,
        String lifecycleStatus,
        String version,
        String tag,
        Boolean hasDescription
) {
}
