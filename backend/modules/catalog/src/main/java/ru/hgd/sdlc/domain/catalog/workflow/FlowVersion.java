package ru.hgd.sdlc.domain.catalog.workflow;

import lombok.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlowVersion {
    private UUID id;

    private String flowId;

    private String version;

    private String canonicalName;

    private FlowStatus status;

    private String title;

    private String description;

    private String startNodeId;

    private String codingAgent;

    private String flowYaml;

    private String checksum;

    private String teamCode;

    private String platformCode;

    private List<String> tags;

    private String flowKind;

    private String riskLevel;

    private String scope;

    private FlowApprovalStatus approvalStatus;

    private String approvedBy;

    private Instant approvedAt;

    private Instant publishedAt;

    private String sourceRef;

    private String sourcePath;

    private FlowLifecycleStatus lifecycleStatus;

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
