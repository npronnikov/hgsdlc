package ru.hgd.sdlc.application.catalog.workflow.query;

public record FlowCatalogQuery(
        String cursor,
        Integer limit,
        String search,
        String codingAgent,
        String teamCode,
        String scope,
        String platformCode,
        String flowKind,
        String riskLevel,
        String lifecycleStatus,
        String tag,
        String status,
        String version,
        Boolean hasDescription
) {
}
