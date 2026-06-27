package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Optional;
import java.util.UUID;

public interface ExecutionFindUseCase {
    RunEntity findRun(UUID runId);

    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    GateChangesResult findGateChanges(UUID gateId, User user);

    GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user);

    ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset);
}
