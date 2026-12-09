package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;

import java.util.UUID;

public interface RunOwnerDebugContinuation {
    DebugContinuationOptionsResult options(UUID runId, String nodeId, String authorization);

    DebugContinuationOperation continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, String authorization);

    DebugContinuationOperation retryRestore(UUID runId, UUID operationId, String authorization);
}
