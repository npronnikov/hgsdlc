package ru.hgd.sdlc.application.catalog.workflow.result;

import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.util.List;

public record FlowCatalogPage(
        List<FlowVersion> items,
        String nextCursor,
        boolean hasMore
) {
}
