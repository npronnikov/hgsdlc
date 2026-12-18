package ru.hgd.sdlc.adapters.persistence.catalog.subagent;

import ru.hgd.sdlc.domain.catalog.subagent.*;

import jakarta.persistence.*;
import lombok.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.persistence.StringListJsonConverter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "SubagentVersion")
@Table(name = "subagents")
public class SubagentVersionPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "subagent_id", nullable = false, length = 255)
    private String subagentId;

    @Column(nullable = false, length = 32)
    private String version;

    @Column(name = "canonical_name", nullable = false, length = 255, unique = true)
    private String canonicalName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private SubagentStatus status;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(nullable = false, length = 512)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "coding_agent", nullable = false, length = 64)
    private SubagentProvider codingAgent;

    @Column(name = "definition_content", nullable = false, columnDefinition = "TEXT")
    private String definitionContent;

    @Column(name = "checksum", length = 128)
    private String checksum;

    @Column(name = "team_code", length = 128)
    private String teamCode;

    @Column(name = "platform_code", length = 32)
    private String platformCode;

    @Convert(converter = StringListJsonConverter.class)
    @Column(name = "tags_json", columnDefinition = "TEXT")
    private java.util.List<String> tags;

    @Column(name = "scope", length = 32)
    private String scope;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", length = 32)
    private SubagentApprovalStatus approvalStatus;

    @Column(name = "approved_by", length = 128)
    private String approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "source_ref", length = 128)
    private String sourceRef;

    @Column(name = "source_path", length = 512)
    private String sourcePath;

    @Enumerated(EnumType.STRING)
    @Column(name = "lifecycle_status", length = 32)
    private SubagentLifecycleStatus lifecycleStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "publication_status", length = 32)
    private PublicationStatus publicationStatus;

    @Column(name = "published_commit_sha", length = 64)
    private String publishedCommitSha;

    @Column(name = "published_pr_url", length = 1024)
    private String publishedPrUrl;

    @Column(name = "last_publish_error", columnDefinition = "TEXT")
    private String lastPublishError;

    @Column(name = "forked_from", length = 255)
    private String forkedFrom;

    @Column(name = "forked_by", length = 128)
    private String forkedBy;

    @Column(name = "saved_by", nullable = false, length = 128)
    private String savedBy;

    @Column(name = "saved_at", nullable = false)
    private Instant savedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    public static SubagentVersionPersistenceEntity fromDomain(SubagentVersion value) {
        return SubagentVersionPersistenceEntity.builder()
                .id(value.getId())
                .subagentId(value.getSubagentId())
                .version(value.getVersion())
                .canonicalName(value.getCanonicalName())
                .status(value.getStatus())
                .name(value.getName())
                .description(value.getDescription())
                .codingAgent(value.getCodingAgent())
                .definitionContent(value.getDefinitionContent())
                .checksum(value.getChecksum())
                .teamCode(value.getTeamCode())
                .platformCode(value.getPlatformCode())
                .tags(value.getTags())
                .scope(value.getScope())
                .approvalStatus(value.getApprovalStatus())
                .approvedBy(value.getApprovedBy())
                .approvedAt(value.getApprovedAt())
                .publishedAt(value.getPublishedAt())
                .sourceRef(value.getSourceRef())
                .sourcePath(value.getSourcePath())
                .lifecycleStatus(value.getLifecycleStatus())
                .publicationStatus(value.getPublicationStatus())
                .publishedCommitSha(value.getPublishedCommitSha())
                .publishedPrUrl(value.getPublishedPrUrl())
                .lastPublishError(value.getLastPublishError())
                .forkedFrom(value.getForkedFrom())
                .forkedBy(value.getForkedBy())
                .savedBy(value.getSavedBy())
                .savedAt(value.getSavedAt())
                .resourceVersion(value.getResourceVersion())
                .build();
    }

    public SubagentVersion toDomain() {
        return SubagentVersion.builder()
                .id(id)
                .subagentId(subagentId)
                .version(version)
                .canonicalName(canonicalName)
                .status(status)
                .name(name)
                .description(description)
                .codingAgent(codingAgent)
                .definitionContent(definitionContent)
                .checksum(checksum)
                .teamCode(teamCode)
                .platformCode(platformCode)
                .tags(tags)
                .scope(scope)
                .approvalStatus(approvalStatus)
                .approvedBy(approvedBy)
                .approvedAt(approvedAt)
                .publishedAt(publishedAt)
                .sourceRef(sourceRef)
                .sourcePath(sourcePath)
                .lifecycleStatus(lifecycleStatus)
                .publicationStatus(publicationStatus)
                .publishedCommitSha(publishedCommitSha)
                .publishedPrUrl(publishedPrUrl)
                .lastPublishError(lastPublishError)
                .forkedFrom(forkedFrom)
                .forkedBy(forkedBy)
                .savedBy(savedBy)
                .savedAt(savedAt)
                .resourceVersion(resourceVersion)
                .build();
    }
}
