package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;

import java.util.UUID;

public interface ExecutionDebugContinuationUseCase extends DebugContinuationCommands, OwnedDebugContinuationCommands {
    DebugContinuationEntity continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, User user);

    DebugContinuationEntity retryRestore(UUID runId, UUID operationId, User user);
}
