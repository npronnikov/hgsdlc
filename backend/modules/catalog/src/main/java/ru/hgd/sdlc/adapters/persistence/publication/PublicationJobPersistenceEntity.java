package ru.hgd.sdlc.adapters.persistence.publication;

import ru.hgd.sdlc.domain.publication.*;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "PublicationJob")
@Table(name = "publication_jobs")
public class PublicationJobPersistenceEntity {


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

    public static PublicationJobPersistenceEntity fromDomain(PublicationJob value) {
        return PublicationJobPersistenceEntity.builder()
                .id(value.getId())
                .requestId(value.getRequestId())
                .entityType(value.getEntityType())
                .entityId(value.getEntityId())
                .version(value.getVersion())
                .status(value.getStatus())
                .step(value.getStep())
                .attemptNo(value.getAttemptNo())
                .branchName(value.getBranchName())
                .prUrl(value.getPrUrl())
                .prNumber(value.getPrNumber())
                .commitSha(value.getCommitSha())
                .gitPreparationJson(value.getGitPreparationJson())
                .logExcerpt(value.getLogExcerpt())
                .error(value.getError())
                .startedAt(value.getStartedAt())
                .finishedAt(value.getFinishedAt())
                .createdAt(value.getCreatedAt())
                .build();
    }

    public PublicationJob toDomain() {
        return PublicationJob.builder()
                .id(id)
                .requestId(requestId)
                .entityType(entityType)
                .entityId(entityId)
                .version(version)
                .status(status)
                .step(step)
                .attemptNo(attemptNo)
                .branchName(branchName)
                .prUrl(prUrl)
                .prNumber(prNumber)
                .commitSha(commitSha)
                .gitPreparationJson(gitPreparationJson)
                .logExcerpt(logExcerpt)
                .error(error)
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .createdAt(createdAt)
                .build();
    }
}
