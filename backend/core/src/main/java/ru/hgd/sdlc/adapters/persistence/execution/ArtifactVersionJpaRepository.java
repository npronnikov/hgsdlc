package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ArtifactVersionJpaRepository extends JpaRepository<ArtifactVersionEntity, UUID> {
    Optional<ArtifactVersionEntity> findByRunIdAndNodeIdAndArtifactKey(UUID runId, String nodeId, String artifactKey);

    Optional<ArtifactVersionEntity> findByRunIdAndNodeIdAndArtifactKeyAndIdentityKey(
            UUID runId, String nodeId, String artifactKey, String identityKey);

    @Query("select coalesce(max(a.versionNo), 0) from ArtifactVersionEntity a "
            + "where a.runId = :runId and a.nodeId = :nodeId and a.artifactKey = :artifactKey")
    int findMaxVersionNoByRunIdAndNodeIdAndArtifactKey(
            @Param("runId") UUID runId, @Param("nodeId") String nodeId, @Param("artifactKey") String artifactKey);

    Optional<ArtifactVersionEntity> findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(UUID runId, String artifactKey);

    List<ArtifactVersionEntity> findByRunIdOrderByCreatedAtDesc(UUID runId);

    List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind);

    @Query("select a from ArtifactVersionEntity a join NodeExecutionEntity e on e.id = a.nodeExecutionId "
            + "where a.runId = :runId and a.artifactKey = :artifactKey and e.runId = :runId "
            + "and e.currentLine = true and e.status = ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED "
            + "order by a.createdAt desc, a.versionNo desc")
    List<ArtifactVersionEntity> findActiveByRunIdAndArtifactKey(UUID runId, String artifactKey);

    @Query("select a from ArtifactVersionEntity a join NodeExecutionEntity e on e.id = a.nodeExecutionId "
            + "where a.runId = :runId and a.nodeId = :nodeId and a.artifactKey = :artifactKey "
            + "and e.runId = :runId and e.nodeId = :nodeId and e.currentLine = true "
            + "and e.status = ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED "
            + "order by a.versionNo desc, a.createdAt desc")
    List<ArtifactVersionEntity> findActiveByRunIdAndNodeIdAndArtifactKey(UUID runId, String nodeId, String artifactKey);

    @Query("select a from ArtifactVersionEntity a join NodeExecutionEntity e on e.id = a.nodeExecutionId "
            + "where a.runId = :runId and e.runId = :runId "
            + "and a.kind = ru.hgd.sdlc.domain.execution.ArtifactKind.PRODUCED "
            + "and e.currentLine = true and e.status = ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED "
            + "order by a.createdAt desc, a.versionNo desc")
    List<ArtifactVersionEntity> findActiveProducedByRunId(UUID runId);

    List<ArtifactVersionEntity> findByNodeExecutionIdAndKind(UUID nodeExecutionId, ArtifactKind kind);

    List<ArtifactVersionEntity> findByNodeExecutionId(UUID nodeExecutionId);

    @Modifying
    @Query("delete from ArtifactVersionEntity a where a.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);
}
