package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ProjectRulesUpdateRequest(
        @JsonProperty("rules_markdown") String rulesMarkdown,
        @JsonProperty("rules_materialization_policy") String rulesMaterializationPolicy,
        @JsonProperty("resource_version") Long resourceVersion
) {
}
