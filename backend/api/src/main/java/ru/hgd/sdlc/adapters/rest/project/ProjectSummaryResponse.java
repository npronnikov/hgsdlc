package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProjectSummaryResponse(
        @JsonProperty("id") UUID id,
        @JsonProperty("name") String name,
        @JsonProperty("description") String description,
        @JsonProperty("team_id") UUID teamId,
        @JsonProperty("team_name") String teamName,
        @JsonProperty("scm_provider_id") UUID scmProviderId,
        @JsonProperty("status") String status,
        @JsonProperty("last_run_id") UUID lastRunId,
        @JsonProperty("updated_at") Instant updatedAt,
        @JsonProperty("resource_version") long resourceVersion,
        @JsonProperty("repositories") List<ProjectRepositoryResponse> repositories
) {
    public ProjectSummaryResponse {
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
    }
}
