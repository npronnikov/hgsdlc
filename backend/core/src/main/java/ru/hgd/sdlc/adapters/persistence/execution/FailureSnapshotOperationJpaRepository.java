package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FailureSnapshotOperationJpaRepository extends JpaRepository<FailureSnapshotOperationEntity, UUID> {
    Optional<FailureSnapshotOperationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey);

    Optional<FailureSnapshotOperationEntity> findFirstByRunIdOrderByCreatedAtDescIdDesc(UUID runId);

    Optional<FailureSnapshotOperationEntity> findByIdAndRunId(UUID id, UUID runId);

    List<FailureSnapshotOperationEntity> findByRunIdAndHasUnresolvedLocalSnapshotTrueOrderByCreatedAtDescIdDesc(
            UUID runId);

    @Query(value = """
            SELECT s.* FROM failure_snapshot_operations s
            JOIN runs r ON r.id = s.run_id
            JOIN run_workers w ON w.worker_id = r.worker_id
            WHERE r.worker_id = :workerId AND w.incarnation_id = :incarnationId
                AND w.state = 'READY' AND w.settings_applied_revision = :settingsRevision
                AND r.status = 'FAILED' AND r.cleared_at IS NULL
                AND s.status = 'PENDING' AND s.has_unresolved_local_snapshot
                AND (CAST(:afterOperationId AS uuid) IS NULL OR s.id > CAST(:afterOperationId AS uuid))
            ORDER BY s.id
            LIMIT :limit
            """, nativeQuery = true)
    List<FailureSnapshotOperationEntity> findPendingOwned(@Param("workerId") String workerId,
            @Param("incarnationId") UUID incarnationId, @Param("settingsRevision") long settingsRevision,
            @Param("afterOperationId") UUID afterOperationId, @Param("limit") int limit);
}
