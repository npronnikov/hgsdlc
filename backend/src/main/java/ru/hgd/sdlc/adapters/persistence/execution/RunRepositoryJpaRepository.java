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

    Optional<RunRepositoryEntity> findByRunIdAndAlias(UUID runId, String alias);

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
              and repo.alias = :alias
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

    @Modifying
    @Query("delete from RunRepositoryEntity repo where repo.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);
}
