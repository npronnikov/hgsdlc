package ru.hgd.sdlc.adapters.rest.catalog.subagent;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record SubagentCatalogQueryResponse(
        @JsonProperty("items") List<SubagentSummaryResponse> items,
        @JsonProperty("next_cursor") String nextCursor,
        @JsonProperty("has_more") boolean hasMore
) {
}
