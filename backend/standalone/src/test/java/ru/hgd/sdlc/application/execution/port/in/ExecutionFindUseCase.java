package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionFindUseCase {
    RunEntity findRun(UUID runId);

    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds);

    GateChangesResult findGateChanges(UUID gateId, User user);

    GateChangesResult findGateChanges(UUID gateId, User user, String authorization);

    GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user);

    GateDiffResult findGateDiff(UUID gateId, String path, String reviewHeadSha, User user, String authorization);

    ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId);

    ArtifactContentResult findArtifactContent(UUID runId, UUID artifactVersionId, User user, String authorization);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source, User user, String authorization);

    RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user);

    RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user, String authorization);

    RunCodeChangesResult findRunCodeChanges(UUID runId, User user);

    RunCodeChangesResult findRunCodeChanges(UUID runId, User user, String authorization);

    RunFileDiffResult findRunFileDiff(UUID runId, String path, User user);

    RunFileDiffResult findRunFileDiff(UUID runId, String path, User user, String authorization);

    RunFileContentResult findRunFileContent(UUID runId, String path, User user);

    RunFileContentResult findRunFileContent(UUID runId, String path, User user, String authorization);

    RunRawFileResult findRunRawFile(UUID runId, String path, User user);

    RunRawFileResult findRunRawFile(UUID runId, String path, User user, String authorization);
}
