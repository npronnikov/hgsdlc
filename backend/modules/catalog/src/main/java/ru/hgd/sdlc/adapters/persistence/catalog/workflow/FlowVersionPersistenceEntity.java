package ru.hgd.sdlc.adapters.persistence.catalog.workflow;

import ru.hgd.sdlc.domain.catalog.workflow.*;

import jakarta.persistence.*;
import lombok.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.persistence.StringListJsonConverter;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "FlowVersion")
@Table(name = "flows")
public class FlowVersionPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "flow_id", nullable = false, length = 255)
    private String flowId;

    @Column(nullable = false, length = 32)
    private String version;

    @Column(name = "canonical_name", nullable = false, length = 255, unique = true)
    private String canonicalName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private FlowStatus status;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(length = 1024)
    private String description;

    @Column(name = "start_node_id", nullable = false, length = 255)
    private String startNodeId;

    @Column(name = "coding_agent", nullable = false, length = 64)
    private String codingAgent;

    @Column(name = "flow_yaml", nullable = false, columnDefinition = "TEXT")
    private String flowYaml;

    @Column(name = "checksum", length = 128)
    private String checksum;

    @Column(name = "team_code", length = 128)
    private String teamCode;

    @Column(name = "platform_code", length = 32)
    private String platformCode;

    @Convert(converter = StringListJsonConverter.class)
    @Column(name = "tags_json", columnDefinition = "TEXT")
    private List<String> tags;

    @Column(name = "flow_kind", length = 64)
    private String flowKind;

    @Column(name = "risk_level", length = 32)
    private String riskLevel;

    @Column(name = "scope", length = 32)
    private String scope;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", length = 32)
    private FlowApprovalStatus approvalStatus;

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
    private FlowLifecycleStatus lifecycleStatus;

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

    public static FlowVersionPersistenceEntity fromDomain(FlowVersion value) {
        return FlowVersionPersistenceEntity.builder()
                .id(value.getId())
                .flowId(value.getFlowId())
                .version(value.getVersion())
                .canonicalName(value.getCanonicalName())
                .status(value.getStatus())
                .title(value.getTitle())
                .description(value.getDescription())
                .startNodeId(value.getStartNodeId())
                .codingAgent(value.getCodingAgent())
                .flowYaml(value.getFlowYaml())
                .checksum(value.getChecksum())
                .teamCode(value.getTeamCode())
                .platformCode(value.getPlatformCode())
                .tags(value.getTags() == null ? null : new java.util.ArrayList<>(value.getTags()))
                .flowKind(value.getFlowKind())
                .riskLevel(value.getRiskLevel())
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

    public FlowVersion toDomain() {
        return FlowVersion.builder()
                .id(id)
                .flowId(flowId)
                .version(version)
                .canonicalName(canonicalName)
                .status(status)
                .title(title)
                .description(description)
                .startNodeId(startNodeId)
                .codingAgent(codingAgent)
                .flowYaml(flowYaml)
                .checksum(checksum)
                .teamCode(teamCode)
                .platformCode(platformCode)
                .tags(tags == null ? null : new java.util.ArrayList<>(tags))
                .flowKind(flowKind)
                .riskLevel(riskLevel)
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
