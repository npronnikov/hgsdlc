package ru.hgd.sdlc.domain.publication;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "publication_jobs")
public class PublicationJob {
    public static final String DB_SOURCE_REF = "db";
    public static final String CATALOG_PR_TARGET_PREFIX = "catalog-pr-target-v1:";

    public static final String PR_CLOSED_STEP = "pr_closed";
    public static final String PR_COMMIT_MISMATCH_STEP = "pr_commit_mismatch";
    public static final String PR_CLOSED_ERROR = "PR closed without merge";

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "request_id")
    private UUID requestId;

    @Enumerated(EnumType.STRING)
    @Column(name = "entity_type", nullable = false, length = 32)
    private PublicationEntityType entityType;

    @Column(name = "entity_id", nullable = false, length = 255)
    private String entityId;

    @Column(nullable = false, length = 64)
    private String version;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PublicationJobStatus status;

    @Column(length = 64)
    private String step;

    @Column(name = "attempt_no", nullable = false)
    private int attemptNo;

    @Column(name = "branch_name", length = 255)
    private String branchName;

    @Column(name = "pr_url", length = 1024)
    private String prUrl;

    @Column(name = "pr_number")
    private Integer prNumber;

    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(name = "git_preparation_json", columnDefinition = "TEXT")
    private String gitPreparationJson;

    @Column(name = "log_excerpt", columnDefinition = "TEXT")
    private String logExcerpt;

    @Column(name = "error", columnDefinition = "TEXT")
    private String error;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static PublicationJob direct(PublicationEntityType type, String entityId, String version, Instant now) {
        return PublicationJob.builder()
                .id(UUID.randomUUID())
                .requestId(null)
                .entityType(type)
                .entityId(entityId)
                .version(version)
                .status(PublicationJobStatus.RUNNING)
                .step("prepare")
                .attemptNo(1)
                .startedAt(now)
                .createdAt(now)
                .build();
    }

    public void beginDatabaseFinalize() {
        step = "db_finalize";
        branchName = null;
    }
}
