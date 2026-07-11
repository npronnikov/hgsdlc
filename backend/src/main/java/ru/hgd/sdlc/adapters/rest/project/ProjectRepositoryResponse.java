package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record ProjectRepositoryResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("alias") String alias,
        @JsonProperty("repo_url") String repoUrl,
        @JsonProperty("default_branch") String defaultBranch,
        @JsonProperty("primary") boolean primary
) {
}
