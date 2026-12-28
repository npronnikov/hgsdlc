package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;

import java.util.UUID;

public interface RunOwnerFailureSnapshot {
    boolean isAvailable(UUID runId, String authorization);

    CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String branch, String authorization);

    FailureSnapshotResult retryPush(UUID runId, UUID operationId, String authorization);
}
