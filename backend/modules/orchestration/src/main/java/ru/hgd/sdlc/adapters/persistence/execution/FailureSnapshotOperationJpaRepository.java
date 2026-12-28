package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FailureSnapshotOperationJpaRepository extends JpaRepository<FailureSnapshotOperationEntity, UUID> {
    Optional<FailureSnapshotOperationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey);

    Optional<FailureSnapshotOperationEntity> findFirstByRunIdOrderByCreatedAtDescIdDesc(UUID runId);

    Optional<FailureSnapshotOperationEntity> findFirstByRunIdAndBranchNameOrderByCreatedAtDescIdDesc(UUID runId, String branchName);

    Optional<FailureSnapshotOperationEntity> findByIdAndRunId(UUID id, UUID runId);

    List<FailureSnapshotOperationEntity> findByRunIdAndHasUnresolvedLocalSnapshotTrueOrderByCreatedAtDescIdDesc(
            UUID runId);

}
