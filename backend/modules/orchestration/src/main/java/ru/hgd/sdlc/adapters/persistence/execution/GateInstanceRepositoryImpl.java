package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class GateInstanceRepositoryImpl implements ExecutionGateInstanceRepository {
    private final GateInstanceJpaRepository repository;
    public GateInstanceRepositoryImpl(GateInstanceJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<GateInstanceEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<UUID> findRunIdByGateId(UUID id) {
        return repository.findRunIdByGateId(id);
    }

    @Override
    public Optional<GateInstanceEntity> findByNodeExecutionIdAndClarificationTurn(UUID executionId, int turn) {
        return repository.findByNodeExecutionIdAndClarificationTurn(executionId, turn);
    }

    @Override
    public Optional<GateInstanceEntity> findByIdAndProjectTeamId(UUID id, UUID teamId) {
        return repository.findByIdAndProjectTeamId(id, teamId);
    }
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<GateInstanceEntity> findByIdForShare(UUID id) {
        return repository.findByIdForShare(id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<GateInstanceEntity> findByIdForUpdate(UUID id) {
        return repository.findByIdForUpdate(id);
    }

    @Override
    public GateInstanceEntity save(GateInstanceEntity gate) {
        return repository.save(gate);
    }
    @Override
    public Optional<GateInstanceEntity> findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
            UUID runId,
            Collection<GateStatus> statuses
    ) {
        return repository.findFirstByRunIdAndStatusInOrderByOpenedAtDescIdDesc(runId, statuses);
    }

    @Override
    public List<GateInstanceEntity> findLatestByRunIdInAndStatusIn(Collection<UUID> runIds, Collection<GateStatus> statuses) {
        if (runIds == null || runIds.isEmpty() || statuses.isEmpty()) {
            return List.of();
        }
        return repository.findLatestByRunIdInAndStatusIn(runIds, statuses);
    }

    @Override
    @Transactional(readOnly = true)
    public List<GateReviewerRow> findLatestWithPendingReviewers(Collection<UUID> runIds, Collection<GateStatus> statuses) {
        if (runIds == null || runIds.isEmpty() || statuses.isEmpty()) return List.of();
        return repository.findLatestWithPendingReviewers(runIds, statuses);
    }

    @Override
    public long countByStatusIn(Collection<GateStatus> statuses) {
        return repository.countByStatusIn(statuses);
    }
    @Override
    public List<GateInstanceEntity> findByStatusInOrderByOpenedAtAsc(Collection<GateStatus> statuses) {
        return repository.findByStatusInOrderByOpenedAtAsc(statuses);
    }

    @Override
    public List<GateInstanceEntity> findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(
            Collection<GateStatus> statuses,
            UUID teamId
    ) {
        return repository.findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(statuses, teamId);
    }
    @Override
    public List<GateInstanceEntity> findByRunIdOrderByOpenedAtDesc(UUID runId) {
        return repository.findByRunIdOrderByOpenedAtDesc(runId);
    }

    @Override
    public List<GateInstanceEntity> findByRunIdInOrderByOpenedAtDesc(Collection<UUID> runIds) {
        return repository.findByRunIdInOrderByOpenedAtDesc(runIds);
    }

    @Override
    public void deleteByRunIdIn(Collection<UUID> runIds) {
        repository.deleteByRunIdIn(runIds);
    }
}
