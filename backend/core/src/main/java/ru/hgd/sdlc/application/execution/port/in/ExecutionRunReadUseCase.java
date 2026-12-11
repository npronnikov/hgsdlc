package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRunReadUseCase extends ExecutionAuditUseCase {
    RunEntity findRun(UUID runId);

    List<RunEntity> findDebugRuns(String canonicalName, int limit, User user);

    List<RunRepositoryEntity> findRunRepositories(UUID runId);

    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds);

    List<NodeExecutionEntity> findNodeExecutions(UUID runId);

    List<ArtifactVersionEntity> findArtifacts(UUID runId);

    Optional<String> findRunWorkerId(UUID runId);

    List<String> retryableNodeErrorCodes();

    RunLaunchParams findRunLaunchParams(UUID runId);
}
