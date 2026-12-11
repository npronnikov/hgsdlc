package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class FailureSnapshotRepositoryImpl implements FailureSnapshotRepository {
    private final FailureSnapshotOperationJpaRepository repository;
    private final TransactionTemplate insertionTransaction;

    public FailureSnapshotRepositoryImpl(
            FailureSnapshotOperationJpaRepository repository,
            PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.insertionTransaction = new TransactionTemplate(transactionManager);
        this.insertionTransaction.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Optional<FailureSnapshotOperationEntity> findByRunIdAndRequestKey(UUID runId, String requestKey) {
        return repository.findByRunIdAndRequestKey(runId, requestKey);
    }

    @Override
    public Optional<FailureSnapshotOperationEntity> findLatestByRunId(UUID runId) {
        return repository.findFirstByRunIdOrderByCreatedAtDescIdDesc(runId);
    }

    @Override
    public Optional<FailureSnapshotOperationEntity> findByIdAndRunId(UUID id, UUID runId) {
        return repository.findByIdAndRunId(id, runId);
    }

    @Override
    public FailureSnapshotOperationEntity createIfAbsent(FailureSnapshotOperationEntity operation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("createIfAbsent requires a committed run and no active transaction");
        }
        Optional<FailureSnapshotOperationEntity> existing = findByRunIdAndRequestKey(
                operation.getRunId(), operation.getRequestKey());
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return insertionTransaction.execute(status -> repository.saveAndFlush(operation));
        } catch (DataIntegrityViolationException ex) {
            return findByRunIdAndRequestKey(operation.getRunId(), operation.getRequestKey())
                    .orElseThrow(() -> ex);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public FailureSnapshotOperationEntity createForLockedRun(FailureSnapshotOperationEntity operation) {
        return findByRunIdAndRequestKey(operation.getRunId(), operation.getRequestKey())
                .orElseGet(() -> repository.saveAndFlush(operation));
    }

    @Override
    @Transactional
    public FailureSnapshotOperationEntity updateRepositoryState(
            UUID operationId,
            long expectedResourceVersion,
            String repositoryStatesJson,
            FailureSnapshotStatus status,
            boolean hasUnresolvedLocalSnapshot
    ) {
        FailureSnapshotOperationEntity operation = repository.findById(operationId).orElseThrow();
        if (operation.getResourceVersion() != expectedResourceVersion) {
            throw new OptimisticLockingFailureException(
                    "Failure snapshot operation version changed: " + operationId);
        }
        operation.setRepositoryStatesJson(repositoryStatesJson);
        operation.setStatus(status);
        operation.setHasUnresolvedLocalSnapshot(hasUnresolvedLocalSnapshot);
        operation.setUpdatedAt(Instant.now());
        return repository.saveAndFlush(operation);
    }

    @Override
    public List<FailureSnapshotOperationEntity> findUnresolvedByRunId(UUID runId) {
        return repository.findByRunIdAndHasUnresolvedLocalSnapshotTrueOrderByCreatedAtDescIdDesc(runId);
    }

    @Override
    public List<FailureSnapshotOperationEntity> findPendingOwned(Identity owner, long settingsRevision,
                                                                  UUID afterOperationId, int limit) {
        return repository.findPendingOwned(owner.workerId(), owner.incarnationId(), settingsRevision, afterOperationId, limit);
    }
}
