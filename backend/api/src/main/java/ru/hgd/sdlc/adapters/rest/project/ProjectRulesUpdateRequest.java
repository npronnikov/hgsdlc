package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ProjectRulesUpdateRequest(
        @JsonProperty("rules_bootstrap_markdown") String rulesBootstrapMarkdown,
        @JsonProperty("resource_version") Long resourceVersion
) {
}
