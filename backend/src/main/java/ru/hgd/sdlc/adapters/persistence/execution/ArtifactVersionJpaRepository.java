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

    Optional<ArtifactVersionEntity> findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(UUID runId, String artifactKey);

    List<ArtifactVersionEntity> findByRunIdOrderByCreatedAtDesc(UUID runId);

    List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind);

    @Modifying
    @Query("delete from ArtifactVersionEntity a where a.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);
}
