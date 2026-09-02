package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class RunRepositoryImpl implements ExecutionRunRepository {
    private final RunJpaRepository repository;
    public RunRepositoryImpl(RunJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<RunEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public Optional<RunEntity> findByIdAndProjectTeamId(UUID id, UUID teamId) {
        return repository.findByIdAndProjectTeamId(id, teamId);
    }
    @Override
    public RunEntity save(RunEntity run) {
        return repository.save(run);
    }
    @Override
    public List<RunEntity> saveAll(List<RunEntity> runs) {
        return repository.saveAll(runs);
    }
    @Override
    public void flush() {
        repository.flush();
    }
    @Override
    public List<RunCleanupCandidate> findAllCleanupCandidates() {
        return repository.findAllCleanupCandidates();
    }
    @Override
    public Optional<RunStatus> findStatusById(UUID id) {
        return repository.findStatusById(id);
    }
    @Override
    public List<RunEntity> findAllByOrderByCreatedAtDesc(Pageable pageable) {
        return repository.findAllByOrderByCreatedAtDesc(pageable);
    }

    @Override
    public List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId) {
        return repository.findByProjectTeamIdOrderByCreatedAtDesc(teamId);
    }

    @Override
    public List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId, Pageable pageable) {
        return repository.findByProjectTeamIdOrderByCreatedAtDesc(teamId, pageable);
    }
    @Override
    public long countByStatusIn(Collection<RunStatus> statuses) {
        return repository.countByStatusIn(statuses);
    }

    @Override
    public long countByStatusInAndProjectTeamId(Collection<RunStatus> statuses, UUID teamId) {
        return repository.countByStatusInAndProjectTeamId(statuses, teamId);
    }

    @Override
    public long countByStatusInAndCreatedAtGreaterThanEqual(Collection<RunStatus> statuses, Instant createdAt) {
        return repository.countByStatusInAndCreatedAtGreaterThanEqual(statuses, createdAt);
    }

    @Override
    public long countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(
            Collection<RunStatus> statuses,
            Instant createdAt,
            UUID teamId
    ) {
        return repository.countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(statuses, createdAt, teamId);
    }
    @Override
    public boolean existsByProjectIdAndTargetBranchAndStatusIn(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    ) {
        return repository.existsByProjectIdAndTargetBranchAndStatusIn(projectId, targetBranch, statuses);
    }
    @Override
    public Optional<BlockingRun> findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    ) {
        return repository.findActiveNonBenchmarkNonDebugRunsByProjectBranchAndStatuses(
                projectId,
                targetBranch,
                statuses,
                PageRequest.of(0, 1)
        ).stream()
                .findFirst()
                .map(run -> new BlockingRun(run.getId(), run.getStatus(), run.getTargetBranch()));
    }

    @Override
    public List<UUID> findOldestQueuedRunIds(int limit) {
        return repository.findOldestQueuedRunIds(PageRequest.of(0, limit));
    }

    @Override
    public List<RunEntity> findByStatusInOrderByCreatedAtAsc(Collection<RunStatus> statuses) {
        return repository.findByStatusInOrderByCreatedAtAsc(statuses);
    }

    @Override
    public List<RunEntity> findByAcpProcessStatusInAndAcpProcessPidIsNotNull(Collection<AcpProcessStatus> statuses) {
        return repository.findByAcpProcessStatusInAndAcpProcessPidIsNotNull(statuses);
    }

    @Override
    public List<RunEntity> findByCreatedAtBeforeOrderByCreatedAtAsc(Instant createdAt) {
        return repository.findByCreatedAtBeforeOrderByCreatedAtAsc(createdAt);
    }
    @Override
    public List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId) {
        return repository.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    @Override
    public List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId, Pageable pageable) {
        return repository.findByProjectIdOrderByCreatedAtDesc(projectId, pageable);
    }

    @Override
    public List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(UUID projectId, UUID teamId) {
        return repository.findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(projectId, teamId);
    }

    @Override
    public List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(UUID projectId, UUID teamId, Pageable pageable) {
        return repository.findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(projectId, teamId, pageable);
    }

    @Override
    public List<RunEntity> findCompletedProductionByProjectIdAndFinishedAtBetween(
            UUID projectId,
            Instant finishedFromInclusive,
            Instant finishedToExclusive
    ) {
        return repository.findCompletedProductionByProjectIdAndFinishedAtBetween(
                projectId,
                finishedFromInclusive,
                finishedToExclusive
        );
    }

    @Override
    public List<RunEntity> findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            Pageable pageable
    ) {
        return repository.findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(flowCanonicalName, debugMode, pageable);
    }

    @Override
    public List<RunEntity> findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            UUID teamId,
            Pageable pageable
    ) {
        return repository.findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
                flowCanonicalName,
                debugMode,
                teamId,
                pageable
        );
    }

    @Override
    public boolean existsActiveByScheduleIdAndStatuses(UUID scheduleId, Collection<RunStatus> statuses) {
        return repository.existsActiveByScheduleIdAndStatuses(scheduleId, statuses);
    }

    @Override
    public Optional<RunEntity> findFirstByScheduleIdOrderByCreatedAtDesc(UUID scheduleId) {
        return repository.findFirstByScheduleIdOrderByCreatedAtDesc(scheduleId);
    }

    @Override
    public void deleteByIdIn(Collection<UUID> runIds) {
        repository.deleteByIdIn(runIds);
    }
}
