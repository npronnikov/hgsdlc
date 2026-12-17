package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.result.FailureSnapshotResult;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunFailureSnapshotUseCase {
    boolean isAvailable(RunEntity run, List<RunRepositoryEntity> repositories, String authorization);

    Optional<FailureSnapshotResult> findLatest(UUID runId);

    Optional<FailureSnapshotResult> findByRequest(UUID runId, String requestKey);

    CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey, String branch, String actorId, String authorization);

    FailureSnapshotResult retryPush(UUID runId, UUID operationId, String actorId, String authorization);
}
