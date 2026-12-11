package ru.hgd.sdlc.adapters.rest.catalog.skill;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record SkillCatalogQueryResponse(
        @JsonProperty("items") List<SkillSummaryResponse> items,
        @JsonProperty("next_cursor") String nextCursor,
        @JsonProperty("has_more") boolean hasMore
) {
}
