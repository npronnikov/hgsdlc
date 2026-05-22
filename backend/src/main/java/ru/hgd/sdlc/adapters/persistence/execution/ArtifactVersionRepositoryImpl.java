package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class ArtifactVersionRepositoryImpl implements ExecutionArtifactVersionRepository {
    private final ArtifactVersionJpaRepository repository;
    public ArtifactVersionRepositoryImpl(ArtifactVersionJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<ArtifactVersionEntity> findById(UUID id) {
        return repository.findById(id);
    }
    @Override
    public ArtifactVersionEntity save(ArtifactVersionEntity artifact) {
        return repository.save(artifact);
    }
    @Override
    public Optional<ArtifactVersionEntity> findByRunIdAndNodeIdAndArtifactKey(UUID runId, String nodeId, String artifactKey) {
        return repository.findByRunIdAndNodeIdAndArtifactKey(runId, nodeId, artifactKey);
    }
    @Override
    public Optional<ArtifactVersionEntity> findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(
            UUID runId,
            String artifactKey
    ) {
        return repository.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(runId, artifactKey);
    }
    @Override
    public List<ArtifactVersionEntity> findByRunIdOrderByCreatedAtDesc(UUID runId) {
        return repository.findByRunIdOrderByCreatedAtDesc(runId);
    }

    @Override
    public List<ArtifactVersionEntity> findByRunIdAndNodeIdAndKind(UUID runId, String nodeId, ArtifactKind kind) {
        return repository.findByRunIdAndNodeIdAndKind(runId, nodeId, kind);
    }

    @Override
    public void deleteByRunIdIn(Collection<UUID> runIds) {
        repository.deleteByRunIdIn(runIds);
    }
}
