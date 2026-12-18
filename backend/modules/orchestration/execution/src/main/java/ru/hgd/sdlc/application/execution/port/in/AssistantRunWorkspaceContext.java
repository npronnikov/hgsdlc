package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface AssistantRunWorkspaceContext {
    GateChangesResult findGateChanges(UUID gateId, User user);

    NodeLogResult findNodeLog(UUID runId, UUID nodeExecutionId, long offset);
}
