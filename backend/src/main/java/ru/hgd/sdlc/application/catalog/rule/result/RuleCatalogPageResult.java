package ru.hgd.sdlc.application.catalog.rule.result;

import java.util.List;

public record RuleCatalogPageResult(
        List<RuleSummaryResult> items,
        String nextCursor,
        boolean hasMore
) {
}
