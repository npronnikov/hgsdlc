package ru.hgd.sdlc.application.execution.find;

import ru.hgd.sdlc.application.execution.dto.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.dto.GateChangesResult;
import ru.hgd.sdlc.application.execution.dto.GateDiffResult;
import ru.hgd.sdlc.application.execution.dto.NodeLogResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Optional;
import java.util.UUID;

public interface ExecutionFindUseCase {
    RunEntity findRun(UUID runId);

    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    GateChangesResult findGateChanges(UUID gateId, User user);

    GateDiffResult findGateDiff(UUID gateId, String path, User user);

    ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset);
}
