package ru.hgd.sdlc.domain.execution;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
@Table(name = "run_repositories")
public class RunRepositoryEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "project_repository_id")
    private UUID projectRepositoryId;

    @Column(nullable = false, length = 64)
    private String alias;

    @Column(name = "repo_url", nullable = false, length = 512)
    private String repoUrl;

    @Column(name = "target_branch", nullable = false, length = 255)
    private String targetBranch;

    @Column(name = "work_branch", nullable = false, length = 255)
    private String workBranch;

    @Column(name = "base_head_sha", length = 64)
    private String baseHeadSha;

    @Column(name = "selection_order", nullable = false)
    @Builder.Default
    private int selectionOrder = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "publish_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus publishStatus = RunPublishStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "push_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus pushStatus = RunPublishStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "pr_status", nullable = false, length = 32)
    @Builder.Default
    private RunPublishStatus prStatus = RunPublishStatus.PENDING;

    @Column(name = "publish_commit_sha", length = 64)
    private String publishCommitSha;

    @Column(name = "pr_url", length = 1024)
    private String prUrl;

    @Column(name = "pr_number")
    private Integer prNumber;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;
}
