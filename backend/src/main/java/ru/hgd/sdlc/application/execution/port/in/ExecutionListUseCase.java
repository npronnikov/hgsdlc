package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.GateWithChatResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.UUID;

public interface ExecutionListUseCase {
    List<RunEntity> findRuns(int limit);

    List<RunEntity> findDebugRuns(String canonicalName, int limit, User user);

    List<RunEntity> findRunsByProject(UUID projectId, int limit);

    List<NodeExecutionEntity> findNodeExecutions(UUID runId);

    List<ArtifactVersionEntity> findArtifacts(UUID runId);

    List<GateWithChatResult> findGatesWithChatByRunId(UUID runId);

    List<GateInstanceEntity> findGateInbox(User user);
}
