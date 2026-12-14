package ru.hgd.sdlc.application.catalog.skill.result;

import java.util.List;

public record SkillCatalogPageResult(
        List<SkillSummaryResult> items,
        String nextCursor,
        boolean hasMore
) {
}
