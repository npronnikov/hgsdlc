package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
public class WorkerFailureSnapshotClient implements RunOwnerFailureSnapshot {
    private final WorkerHttpClient worker;

    public WorkerFailureSnapshotClient(WorkerHttpClient worker) {
        this.worker = worker;
    }

    @Override
    public boolean isAvailable(UUID runId, String authorization) {
        return worker.exchange(runId, WorkerFailureSnapshotRequest.OPERATION_PATH + "availability",
                authorization, null, Boolean.class, identity -> new WorkerFailureSnapshotRequest(identity, null, null));
    }

    @Override
    public CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String branch, String authorization) {
        return worker.exchange(runId, WorkerFailureSnapshotRequest.OPERATION_PATH + "capture",
                authorization, requestKey, CaptureFailureSnapshotOutcome.class,
                identity -> new WorkerFailureSnapshotRequest(identity, null, branch));
    }

    @Override
    public FailureSnapshotResult retryPush(UUID runId, UUID operationId, String authorization) {
        return worker.exchange(runId, WorkerFailureSnapshotRequest.OPERATION_PATH + "retry-push",
                authorization, null, FailureSnapshotResult.class,
                identity -> new WorkerFailureSnapshotRequest(identity, operationId, null));
    }
}
