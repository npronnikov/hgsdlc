package ru.hgd.sdlc.adapters.rest.catalog.rule;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record RuleCatalogQueryResponse(
        @JsonProperty("items") List<RuleSummaryResponse> items,
        @JsonProperty("next_cursor") String nextCursor,
        @JsonProperty("has_more") boolean hasMore
) {
}
