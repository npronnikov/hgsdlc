package ru.hgd.sdlc.application.catalog.skill.query;

public record SkillCatalogQuery(
        String cursor,
        Integer limit,
        String search,
        String codingAgent,
        String status,
        String teamCode,
        String scope,
        String platformCode,
        String skillKind,
        String lifecycleStatus,
        String version,
        String tag,
        Boolean hasDescription
) {
}
