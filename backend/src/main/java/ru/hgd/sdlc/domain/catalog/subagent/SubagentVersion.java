package ru.hgd.sdlc.domain.catalog.subagent;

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
@Entity
@Table(name = "subagents")
public class SubagentVersion {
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

    @Convert(converter = SubagentProvider.PersistenceConverter.class)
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
}
