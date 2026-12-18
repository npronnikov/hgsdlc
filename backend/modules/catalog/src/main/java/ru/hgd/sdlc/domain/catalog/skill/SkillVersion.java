package ru.hgd.sdlc.domain.catalog.skill;

import lombok.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillVersion {
    private UUID id;

    private String skillId;

    private String version;

    private String canonicalName;

    private SkillStatus status;

    private String name;

    private String description;

    private SkillProvider codingAgent;

    private String skillMarkdown;

    private String checksum;

    private String teamCode;

    private String platformCode;

    private java.util.List<String> tags;

    private String skillKind;

    private String scope;

    private SkillApprovalStatus approvalStatus;

    private String approvedBy;

    private Instant approvedAt;

    private Instant publishedAt;

    private String sourceRef;

    private String sourcePath;

    private SkillLifecycleStatus lifecycleStatus;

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
