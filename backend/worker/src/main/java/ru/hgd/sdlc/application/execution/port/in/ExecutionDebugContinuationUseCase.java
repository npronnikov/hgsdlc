package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.UUID;

public interface ExecutionDebugContinuationUseCase extends DebugContinuationCommands {
    DebugContinuationEntity continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, User user);

    DebugContinuationOperation continueOwned(RunWork work, RunStatus expectedStatus, String requestKey,
            UUID checkpointExecutionId, long expectedDraftVersion, long expectedRunVersion, User user);

    DebugContinuationOperation retryOwned(RunWork work, RunStatus expectedStatus, UUID operationId, User user);

    DebugContinuationEntity retryRestore(UUID runId, UUID operationId, User user);
}
