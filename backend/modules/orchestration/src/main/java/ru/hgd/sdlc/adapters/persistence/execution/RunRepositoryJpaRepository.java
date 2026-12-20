package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunRepositoryJpaRepository extends JpaRepository<RunRepositoryEntity, UUID> {
    List<RunRepositoryEntity> findByRunIdOrderBySelectionOrderAscAliasAsc(UUID runId);

    List<RunRepositoryEntity> findByRunIdInOrderByRunIdAscSelectionOrderAscAliasAsc(Collection<UUID> runIds);

    Optional<RunRepositoryEntity> findByRunIdAndAlias(UUID runId, String alias);

    interface PrIdentityRow {
        String getPrStatus();
        String getPrUrl();
        Integer getPrNumber();
    }

    @Query(value = """
            SELECT pr_status AS "prStatus", pr_url AS "prUrl", pr_number AS "prNumber"
            FROM run_repositories WHERE run_id = :runId AND alias = :alias FOR UPDATE
            """, nativeQuery = true)
    Optional<PrIdentityRow> lockPrIdentity(@Param("runId") UUID runId, @Param("alias") String alias);

    @Modifying
    @Query("""
            update RunRepositoryEntity repo
            set repo.baseHeadSha = :baseHeadSha,
                repo.updatedAt = :updatedAt
            where repo.runId = :runId
              and repo.alias = :alias
              and repo.baseHeadSha is null
            """)
    int recordBaseHeadShaIfAbsent(
            @Param("runId") UUID runId,
            @Param("alias") String alias,
            @Param("baseHeadSha") String baseHeadSha,
            @Param("updatedAt") Instant updatedAt
    );

    @Modifying
    @Query("""
            update RunRepositoryEntity repo
            set repo.publishStatus = :publishStatus,
                repo.pushStatus = :pushStatus,
                repo.prStatus = :prStatus,
                repo.publishCommitSha = :commitSha,
                repo.prUrl = :prUrl,
                repo.prNumber = :prNumber,
                repo.updatedAt = :updatedAt
            where repo.runId = :runId
              and repo.alias = :alias and (repo.publishStatus is distinct from :publishStatus
                or repo.pushStatus is distinct from :pushStatus or repo.prStatus is distinct from :prStatus
                or repo.publishCommitSha is distinct from :commitSha or repo.prUrl is distinct from :prUrl
                or repo.prNumber is distinct from :prNumber)
            """)
    int updatePublishState(
            @Param("runId") UUID runId,
            @Param("alias") String alias,
            @Param("publishStatus") RunPublishStatus publishStatus,
            @Param("pushStatus") RunPublishStatus pushStatus,
            @Param("prStatus") RunPublishStatus prStatus,
            @Param("commitSha") String commitSha,
            @Param("prUrl") String prUrl,
            @Param("prNumber") Integer prNumber,
            @Param("updatedAt") Instant updatedAt
    );

    interface PushIntentRow {
        String getCommitSha();
        String getExpectedRemoteSha();
        String getStatus();
        long getRepositoryVersion();
    }

    @Query(value = """
            SELECT publish_commit_sha AS "commitSha", push_expected_remote_sha AS "expectedRemoteSha",
                push_status AS "status", resource_version AS "repositoryVersion"
            FROM run_repositories
            WHERE run_id = :runId AND alias = :alias AND publish_commit_sha IS NOT NULL
                AND push_status IN ('RUNNING', 'UNKNOWN', 'SUCCEEDED', 'FAILED')
            """, nativeQuery = true)
    Optional<PushIntentRow> findPushIntent(@Param("runId") UUID runId, @Param("alias") String alias);

    @Modifying
    @Query(value = """
            UPDATE run_repositories
            SET publish_commit_sha = :commitSha, push_expected_remote_sha = :expectedRemoteSha,
                push_status = 'RUNNING', updated_at = :updatedAt, resource_version = resource_version + 1
            WHERE run_id = :runId AND alias = :alias AND push_status = 'PENDING'
                AND resource_version = :repositoryVersion
                AND (publish_commit_sha IS NULL OR publish_commit_sha = :commitSha)
            """, nativeQuery = true)
    int reservePush(@Param("runId") UUID runId, @Param("alias") String alias, @Param("commitSha") String commitSha,
            @Param("expectedRemoteSha") String expectedRemoteSha, @Param("repositoryVersion") long repositoryVersion,
            @Param("updatedAt") Instant updatedAt);

    @Modifying
    @Query(value = """
            UPDATE run_repositories
            SET push_status = :outcome, updated_at = :updatedAt, resource_version = resource_version + 1
            WHERE run_id = :runId AND alias = :alias AND publish_commit_sha = :commitSha
                AND push_expected_remote_sha IS NOT DISTINCT FROM :expectedRemoteSha
                AND push_status = :previousStatus AND push_status IN ('RUNNING', 'UNKNOWN', 'FAILED')
                AND resource_version = :repositoryVersion
            """, nativeQuery = true)
    int finishPush(@Param("runId") UUID runId, @Param("alias") String alias, @Param("commitSha") String commitSha,
            @Param("expectedRemoteSha") String expectedRemoteSha, @Param("previousStatus") String previousStatus,
            @Param("repositoryVersion") long repositoryVersion, @Param("outcome") String outcome,
            @Param("updatedAt") Instant updatedAt);

    @Modifying
    @Query("delete from RunRepositoryEntity repo where repo.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);
}
