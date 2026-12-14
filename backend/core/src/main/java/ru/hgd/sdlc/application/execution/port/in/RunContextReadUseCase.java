package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunContextReadUseCase extends ExecutionAuditUseCase {
    List<RunRepositoryEntity> findRunRepositories(UUID runId);

    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    List<ArtifactVersionEntity> findArtifacts(UUID runId);
}
