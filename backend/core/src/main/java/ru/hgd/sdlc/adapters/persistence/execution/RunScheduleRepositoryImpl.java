package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class RunScheduleRepositoryImpl implements ExecutionRunScheduleRepository {
    private final RunScheduleJpaRepository repository;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public RunScheduleRepositoryImpl(RunScheduleJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public RunScheduleEntity save(RunScheduleEntity schedule) {
        return repository.save(schedule);
    }

    @Override
    public RunScheduleEntity saveAndFlush(RunScheduleEntity schedule) {
        return repository.saveAndFlush(schedule);
    }

    @Override
    public List<RunScheduleEntity> saveAll(List<RunScheduleEntity> schedules) {
        return repository.saveAll(schedules);
    }

    @Override
    public Optional<RunScheduleEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<RunScheduleEntity> findByIdForUpdate(UUID id) {
        var schedule = repository.findById(id);
        schedule.ifPresent(value -> entityManager.refresh(value, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE));
        return schedule;
    }

    @Override
    public Optional<RunScheduleEntity> findByIdAndProjectTeamId(UUID id, UUID teamId) {
        return repository.findByIdAndProjectTeamId(id, teamId);
    }

    @Override
    public List<RunScheduleEntity> findAllByOrderByCreatedAtDesc() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    @Override
    public List<RunScheduleEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId) {
        return repository.findByProjectTeamIdOrderByCreatedAtDesc(teamId);
    }

    @Override
    public List<RunScheduleEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId) {
        return repository.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    @Override
    public List<RunScheduleEntity> findByLastRunIdIn(Collection<UUID> runIds) {
        return repository.findByLastRunIdIn(runIds);
    }

    @Override
    public List<RunScheduleEntity> findDueActive(Instant now, Pageable pageable) {
        return repository.findByStatusAndNextFireAtLessThanEqualOrderByNextFireAtAsc(
                RunScheduleStatus.ACTIVE,
                now,
                pageable
        );
    }

    @Override
    public List<RunScheduleEntity> findDispatchCandidates(Instant now, UUID afterId, Pageable pageable) {
        return repository.findDispatchCandidates(now, afterId, pageable);
    }

    @Override
    public void delete(RunScheduleEntity schedule) {
        repository.delete(schedule);
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return repository.existsById(id);
    }

    @Override
    public List<RunScheduleEntity> findByStatusAndQueueOnePendingTrue(RunScheduleStatus status, Pageable pageable) {
        return repository.findByStatusAndQueueOnePendingTrueOrderByUpdatedAtAsc(status, pageable);
    }

    @Override
    public int updateLastRunStatusIfLastRunMatches(UUID scheduleId, UUID runId, String lastRunStatus, Instant updatedAt) {
        return repository.updateLastRunStatusIfLastRunMatches(scheduleId, runId, lastRunStatus, updatedAt);
    }
}
