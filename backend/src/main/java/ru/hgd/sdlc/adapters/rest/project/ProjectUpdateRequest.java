package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

public record ProjectUpdateRequest(
        @JsonProperty("name") String name,
        @JsonProperty("description") String description,
        @JsonProperty("repo_url") String repoUrl,
        @JsonProperty("default_branch") String defaultBranch,
        @JsonProperty("team_id") UUID teamId,
        @JsonProperty("resource_version") Long resourceVersion,
        @JsonProperty("repositories") List<ProjectRepositoryRequest> repositories
) {
}
