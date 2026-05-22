package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

public record ProjectCreateRequest(
        @JsonProperty("name") String name,
        @JsonProperty("description") String description,
        @JsonProperty("team_id") UUID teamId,
        @JsonProperty("scm_provider_id") UUID scmProviderId,
        @JsonProperty("repositories") List<ProjectRepositoryRequest> repositories
) {
}
