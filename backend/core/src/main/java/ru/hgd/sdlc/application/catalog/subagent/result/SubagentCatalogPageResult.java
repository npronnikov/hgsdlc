package ru.hgd.sdlc.application.catalog.subagent.result;

import java.util.List;

public record SubagentCatalogPageResult(
        List<SubagentSummaryResult> items,
        String nextCursor,
        boolean hasMore
) {
}
