package ru.hgd.sdlc.application.execution.port.out;

import org.springframework.data.domain.Pageable;
import ru.hgd.sdlc.application.execution.result.RunListCounts;
import ru.hgd.sdlc.application.execution.result.RunListFilter;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRunRepository {
    Optional<RunEntity> findById(UUID id);

    Optional<RunEntity> findByIdForUpdate(UUID id);

    Optional<UUID> findScheduleId(UUID id);

    List<RunEntity> findAllById(Collection<UUID> ids);

    Optional<RunEntity> findByIdAndProjectTeamId(UUID id, UUID teamId);

    RunEntity save(RunEntity run);

    /** Called under the owned Run transition lock. Process telemetry leaves the work version intact. */
    int recordAcpProcess(UUID runId, AcpProcessStatus status, Long pid, Instant startedAt, Instant lastSeenAt, String command);

    /** Clears PID while retaining the last known command and start time for diagnostics. */
    int clearAcpProcess(UUID runId, AcpProcessStatus status, Instant lastSeenAt);

    /** Updates usage under the owned Run transition lock without advancing the work version. */
    void recordOwnedTokenUsage(UUID runId, String tokenUsageJson);

    List<RunEntity> saveAll(List<RunEntity> runs);

    void flush();

    List<RunCleanupCandidate> findAllCleanupCandidates();

    Optional<RunStatus> findStatusById(UUID id);

    /** Under the caller's workflow lock, acquire the current gate guard before marking the run cleared. */
    boolean markCleared(UUID id, Instant clearedAt);

    List<RunEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId);

    List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId, Pageable pageable);

    long countByStatusIn(Collection<RunStatus> statuses);

    long countByStatusInAndProjectTeamId(Collection<RunStatus> statuses, UUID teamId);

    long countByStatusInAndCreatedAtGreaterThanEqual(Collection<RunStatus> statuses, Instant createdAt);

    long countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(
            Collection<RunStatus> statuses,
            Instant createdAt,
            UUID teamId
    );

    boolean existsByProjectIdAndTargetBranchAndStatusIn(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    );

    Optional<BlockingRun> findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    );

    record BlockingRun(UUID id, RunStatus status, String targetBranch) {}

    List<RunEntity> findRuns(RunListFilter filter, int page, int size);

    RunListCounts countRuns(RunListFilter filter);

    List<String> findDistinctRunCreators(UUID teamId, Boolean debugMode);

    List<UUID> findOldestQueuedRunIds(String reason, int limit);

    List<RunEntity> findByStatusInOrderByCreatedAtAsc(Collection<RunStatus> statuses);

    List<RunEntity> findByExternalGateRetryReservedAtIsNotNull();

    List<RunEntity> findByAcpProcessStatusInAndAcpProcessPidIsNotNull(Collection<AcpProcessStatus> statuses);

    List<RunEntity> findByCreatedAtBeforeOrderByCreatedAtAsc(Instant createdAt);

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId, Pageable pageable);

    List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(UUID projectId, UUID teamId);

    List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(UUID projectId, UUID teamId, Pageable pageable);

    List<RunEntity> findCompletedProductionByProjectIdAndFinishedAtBetween(
            UUID projectId,
            Instant finishedFromInclusive,
            Instant finishedToExclusive
    );

    List<RunEntity> findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            Pageable pageable
    );

    List<RunEntity> findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            UUID teamId,
            Pageable pageable
    );

    boolean existsActiveByScheduleIdAndStatuses(UUID scheduleId, Collection<RunStatus> statuses);

    Optional<RunEntity> findFirstByScheduleIdOrderByCreatedAtDesc(UUID scheduleId);

    void deleteByIdIn(Collection<UUID> runIds);
}
