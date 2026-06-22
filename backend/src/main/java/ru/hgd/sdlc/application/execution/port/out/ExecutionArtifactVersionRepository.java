package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionArtifactVersionRepository {
    Optional<ArtifactVersionEntity> findById(UUID id);

    ArtifactVersionEntity save(ArtifactVersionEntity artifact);

    Optional<ArtifactVersionEntity> findByRunIdAndNodeIdAndArtifactKey(UUID runId, String nodeId, String artifactKey);

    Optional<ArtifactVersionEntity> findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(UUID runId, String artifactKey);

    List<ArtifactVersionEntity> findByRunIdOrderByCreatedAtDesc(UUID runId);

    List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
