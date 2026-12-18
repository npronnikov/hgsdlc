package ru.hgd.sdlc.domain.publication;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PublicationJob {
    public static final String DB_SOURCE_REF = "db";
    public static final String CATALOG_PR_TARGET_PREFIX = "catalog-pr-target-v1:";

    public static final String PR_CLOSED_STEP = "pr_closed";
    public static final String PR_COMMIT_MISMATCH_STEP = "pr_commit_mismatch";
    public static final String PR_CLOSED_ERROR = "PR closed without merge";

    private UUID id;

    private UUID requestId;

    private PublicationEntityType entityType;

    private String entityId;

    private String version;

    private PublicationJobStatus status;

    private String step;

    private int attemptNo;

    private String branchName;

    private String prUrl;

    private Integer prNumber;

    private String commitSha;

    private String gitPreparationJson;

    private String logExcerpt;

    private String error;

    private Instant startedAt;

    private Instant finishedAt;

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
