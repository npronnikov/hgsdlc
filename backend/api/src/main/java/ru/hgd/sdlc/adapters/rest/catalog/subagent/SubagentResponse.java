package ru.hgd.sdlc.adapters.rest.catalog.subagent;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;

import java.time.Instant;
import java.util.List;

public record SubagentResponse(
        @JsonProperty("subagent_id") String subagentId,
        @JsonProperty("name") String name,
        @JsonProperty("description") String description,
        @JsonProperty("coding_agent") String codingAgent,
        @JsonProperty("team_code") String teamCode,
        @JsonProperty("platform_code") String platformCode,
        @JsonProperty("tags") List<String> tags,
        @JsonProperty("scope") String scope,
        @JsonProperty("approved_by") String approvedBy,
        @JsonProperty("approved_at") Instant approvedAt,
        @JsonProperty("published_at") Instant publishedAt,
        @JsonProperty("source_ref") String sourceRef,
        @JsonProperty("source_path") String sourcePath,
        @JsonProperty("lifecycle_status") String lifecycleStatus,
        @JsonProperty("publication_status") String publicationStatus,
        @JsonProperty("published_commit_sha") String publishedCommitSha,
        @JsonProperty("published_pr_url") String publishedPrUrl,
        @JsonProperty("last_publish_error") String lastPublishError,
        @JsonProperty("forked_from") String forkedFrom,
        @JsonProperty("forked_by") String forkedBy,
        @JsonProperty("version") String version,
        @JsonProperty("canonical_name") String canonicalName,
        @JsonProperty("status") String status,
        @JsonProperty("definition_content") String definitionContent,
        @JsonProperty("saved_by") String savedBy,
        @JsonProperty("saved_at") Instant savedAt,
        @JsonProperty("resource_version") long resourceVersion
) {
    public static SubagentResponse from(SubagentVersion version) {
        return new SubagentResponse(
                version.getSubagentId(),
                version.getName(),
                version.getDescription(),
                version.getCodingAgent() == null ? null : version.getCodingAgent().name().toLowerCase().replace('_', '-'),
                version.getTeamCode(),
                version.getPlatformCode(),
                version.getTags() == null ? List.of() : version.getTags(),
                version.getScope(),
                version.getApprovedBy(),
                version.getApprovedAt(),
                version.getPublishedAt(),
                version.getSourceRef(),
                version.getSourcePath(),
                version.getLifecycleStatus() == null ? null : version.getLifecycleStatus().name().toLowerCase(),
                version.getPublicationStatus() == null ? null : version.getPublicationStatus().name().toLowerCase(),
                version.getPublishedCommitSha(),
                version.getPublishedPrUrl(),
                version.getLastPublishError(),
                version.getForkedFrom(),
                version.getForkedBy(),
                version.getVersion(),
                version.getCanonicalName(),
                version.getStatus().name().toLowerCase(),
                version.getDefinitionContent(),
                version.getSavedBy(),
                version.getSavedAt(),
                version.getResourceVersion()
        );
    }
}
