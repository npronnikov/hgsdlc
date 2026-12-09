package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
public class WorkerDebugContinuationClient implements RunOwnerDebugContinuation {
    private final WorkerRunWorkspaceClient worker;

    public WorkerDebugContinuationClient(WorkerRunWorkspaceClient worker) {
        this.worker = worker;
    }

    @Override
    public DebugContinuationOptionsResult options(UUID runId, String nodeId, String authorization) {
        return worker.exchange(runId, WorkerDebugContinuationRequest.OPERATION_PATH + "options", authorization, null,
                DebugContinuationOptionsResult.class, identity -> new WorkerDebugContinuationRequest.Options(identity, nodeId));
    }

    @Override
    public DebugContinuationOperation continueRun(UUID runId, String requestKey, UUID checkpointExecutionId,
            long expectedDraftVersion, long expectedRunVersion, String authorization) {
        return worker.exchange(runId, WorkerDebugContinuationRequest.OPERATION_PATH + "continue", authorization, requestKey,
                DebugContinuationOperation.class, identity -> new WorkerDebugContinuationRequest.Continue(identity,
                        checkpointExecutionId, expectedDraftVersion, expectedRunVersion));
    }

    @Override
    public DebugContinuationOperation retryRestore(UUID runId, UUID operationId, String authorization) {
        return worker.exchange(runId, WorkerDebugContinuationRequest.OPERATION_PATH + "retry", authorization, null,
                DebugContinuationOperation.class, identity -> new WorkerDebugContinuationRequest.Retry(identity, operationId));
    }
}
