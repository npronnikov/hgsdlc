package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRunReadUseCase extends RunContextReadUseCase {
    RunEntity findRun(UUID runId);

    List<RunEntity> findDebugRuns(String canonicalName, int limit, User user);

    Map<UUID, GateInstanceEntity> findCurrentGates(Collection<UUID> runIds);

    List<NodeExecutionEntity> findNodeExecutions(UUID runId);

    Optional<String> findRunWorkerId(UUID runId);

    List<String> retryableNodeErrorCodes();

    RunLaunchParams findRunLaunchParams(UUID runId);
}
