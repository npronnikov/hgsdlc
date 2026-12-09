package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FailureSnapshotRepository {
    Optional<FailureSnapshotOperationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey);

    Optional<FailureSnapshotOperationEntity> findLatestByRunId(UUID runId);

    Optional<FailureSnapshotOperationEntity> findByIdAndRunId(UUID id, UUID runId);

    /**
     * Reserves a snapshot operation after its run has committed. Call outside an active transaction;
     * the adapter isolates a unique-key collision and returns the winning operation.
     */
    FailureSnapshotOperationEntity createIfAbsent(FailureSnapshotOperationEntity operation);

    /** Reserves an operation within the transaction that holds the Run ownership lock. */
    FailureSnapshotOperationEntity createForLockedRun(FailureSnapshotOperationEntity operation);

    FailureSnapshotOperationEntity updateRepositoryState(
            UUID operationId,
            long expectedResourceVersion,
            String repositoryStatesJson,
            FailureSnapshotStatus status,
            boolean hasUnresolvedLocalSnapshot
    );

    List<FailureSnapshotOperationEntity> findUnresolvedByRunId(UUID runId);

    List<FailureSnapshotOperationEntity> findPendingOwned(Identity owner, long settingsRevision, UUID afterOperationId, int limit);
}
