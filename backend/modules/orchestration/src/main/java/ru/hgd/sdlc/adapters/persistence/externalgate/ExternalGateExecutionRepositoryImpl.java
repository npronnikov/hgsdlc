package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class ExternalGateExecutionRepositoryImpl implements ExternalGateExecutionRepository {
    private final ExternalGateExecutionJpaRepository repository;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public ExternalGateExecutionRepositoryImpl(ExternalGateExecutionJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public ExternalGateExecutionEntity save(ExternalGateExecutionEntity entity) {
        return repository.save(entity);
    }

    @Override
    public Optional<ExternalGateExecutionEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<ExternalGateExecutionEntity> findByIdForUpdate(UUID id) {
        var execution = repository.findById(id);
        execution.ifPresent(value -> entityManager.refresh(value, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE));
        return execution;
    }

    @Override
    public Optional<ExternalGateExecutionEntity> findByNodeExecutionId(UUID nodeExecutionId) {
        return repository.findByNodeExecutionId(nodeExecutionId);
    }

    @Override
    public List<ExternalGateExecutionEntity> findClaimableDispatch(Instant now) {
        return repository.findClaimableDispatch(now);
    }

    @Override
    public List<ExternalGateExecutionEntity> findDuePolls(Instant now) {
        return repository.findByStatusAndCompletionModeAndNextPollAtLessThanEqual(
                ExternalGateExecutionStatus.WAITING,
                ExternalGateCompletionMode.POLLING,
                now);
    }

    @Override
    public List<ExternalGateExecutionEntity> findExpired(List<ExternalGateExecutionStatus> statuses, Instant now) {
        return repository.findByStatusInAndDeadlineAtLessThanEqual(statuses, now);
    }

    @Override
    public List<ExternalGateExecutionEntity> findByStatusIn(List<ExternalGateExecutionStatus> statuses) {
        return repository.findByStatusIn(statuses);
    }

    @Override
    public List<ExternalGateExecutionEntity> findStuckResolving(Instant cutoff) {
        return repository.findByStatusAndUpdatedAtBefore(ExternalGateExecutionStatus.RESOLVING, cutoff);
    }

    @Override
    public List<ExternalGateExecutionEntity> findResolvedWithoutTransition(Instant finishedBefore) {
        // Семантика расширена с RESOLVED на RESOLVED/TIMED_OUT/FAILED: все три статуса
        // фиксируются отдельной транзакцией до перехода рана и могут осиротеть
        return repository.findTerminalGatesWithRunStillWaiting(finishedBefore);
    }

    @Override
    public List<ExternalGateExecutionEntity> findByRunId(UUID runId) {
        return repository.findByRunIdOrderByStartedAtDesc(runId);
    }
}
