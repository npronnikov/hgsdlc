package ru.hgd.sdlc.domain.catalog.subagent;

import lombok.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubagentVersion {
    private UUID id;

    private String subagentId;

    private String version;

    private String canonicalName;

    private SubagentStatus status;

    private String name;

    private String description;

    private SubagentProvider codingAgent;

    private String definitionContent;

    private String checksum;

    private String teamCode;

    private String platformCode;

    private java.util.List<String> tags;

    private String scope;

    private SubagentApprovalStatus approvalStatus;

    private String approvedBy;

    private Instant approvedAt;

    private Instant publishedAt;

    private String sourceRef;

    private String sourcePath;

    private SubagentLifecycleStatus lifecycleStatus;

    private PublicationStatus publicationStatus;

    private String publishedCommitSha;

    private String publishedPrUrl;

    private String lastPublishError;

    private String forkedFrom;

    private String forkedBy;

    private String savedBy;

    private Instant savedAt;

    private long resourceVersion;
}
