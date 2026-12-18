package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RepositoryView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.ArtifactView;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.List;
import java.util.UUID;

public interface RunContextReadUseCase extends ExecutionAuditUseCase, CurrentGateReadUseCase, RunContextReadViews {
    List<RunRepositoryEntity> findRunRepositories(UUID runId);

    List<ArtifactVersionEntity> findArtifacts(UUID runId);

    @Transactional(readOnly = true)
    default List<RepositoryView> findRepositoryViews(UUID runId) {
        return findRunRepositories(runId).stream().map(RuntimeViewMapper::repository).toList();
    }

    @Transactional(readOnly = true)
    default List<ArtifactView> findArtifactViews(UUID runId) {
        return findArtifacts(runId).stream().map(RuntimeViewMapper::artifact).toList();
    }
}
