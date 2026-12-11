package ru.hgd.sdlc.domain.project;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "project_publication_templates")
public class ProjectPublicationTemplates {
    @Id
    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @Column(name = "publish_commit_message", nullable = false, columnDefinition = "TEXT")
    private String publishCommitMessage;

    @Column(name = "publish_pr_title", nullable = false, columnDefinition = "TEXT")
    private String publishPrTitle;

    @Column(name = "publish_pr_body", nullable = false, columnDefinition = "TEXT")
    private String publishPrBody;

    @Column(name = "human_approval_commit_message", nullable = false, columnDefinition = "TEXT")
    private String humanApprovalCommitMessage;

    @Column(name = "takeover_snapshot_commit_message", nullable = false, columnDefinition = "TEXT")
    private String takeoverSnapshotCommitMessage;

    @Column(name = "failure_snapshot_commit_message", columnDefinition = "TEXT")
    private String failureSnapshotCommitMessage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}
