package ru.hgd.sdlc.adapters.rest.catalog.skill;

import com.fasterxml.jackson.annotation.JsonProperty;

public record SkillFileContentResponse(
        @JsonProperty("path") String path,
        @JsonProperty("text_content") String textContent
) {
}
