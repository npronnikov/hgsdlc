package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunJpaRepository extends JpaRepository<RunEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RunEntity r where r.id = :id")
    Optional<RunEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("select r.scheduleId from RunEntity r where r.id = :id")
    Optional<UUID> findScheduleId(@Param("id") UUID id);

    @Query("""
            select new ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate(
                r.id, r.status, r.createdAt, r.queuedAt, r.startedAt, r.finishedAt, r.workspaceRoot, r.benchmarkProtected)
            from RunEntity r
            order by r.createdAt desc
            """)
    List<RunCleanupCandidate> findAllCleanupCandidates();

    @Query("select r.status from RunEntity r where r.id = :id")
    Optional<RunStatus> findStatusById(@Param("id") UUID id);

    @Modifying
    @Query("""
            update RunEntity r
            set r.acpProcessStatus = :status, r.acpProcessPid = :pid, r.acpProcessStartedAt = :startedAt,
                r.acpProcessLastSeenAt = :lastSeenAt, r.acpProcessCommand = :command
            where r.id = :runId and (r.acpProcessStatus is distinct from :status or r.acpProcessPid is distinct from :pid
                or r.acpProcessStartedAt is distinct from :startedAt or r.acpProcessLastSeenAt is distinct from :lastSeenAt
                or r.acpProcessCommand is distinct from :command)
            """)
    int recordAcpProcess(@Param("runId") UUID runId, @Param("status") AcpProcessStatus status, @Param("pid") Long pid,
            @Param("startedAt") Instant startedAt, @Param("lastSeenAt") Instant lastSeenAt, @Param("command") String command);

    @Modifying
    @Query("""
            update RunEntity r
            set r.acpProcessStatus = :status, r.acpProcessPid = null, r.acpProcessLastSeenAt = :lastSeenAt
            where r.id = :runId and (r.acpProcessStatus is distinct from :status or r.acpProcessPid is not null
                or r.acpProcessLastSeenAt is distinct from :lastSeenAt)
            """)
    int clearAcpProcess(@Param("runId") UUID runId, @Param("status") AcpProcessStatus status,
            @Param("lastSeenAt") Instant lastSeenAt);

    @Modifying
    @Query("update RunEntity r set r.tokenUsageJson = :usage where r.id = :runId and r.tokenUsageJson is distinct from :usage")
    int recordOwnedTokenUsage(@Param("runId") UUID runId, @Param("usage") String usage);

    @Modifying
    @Query("""
            update RunEntity r
            set r.clearedAt = :clearedAt, r.resourceVersion = r.resourceVersion + 1
            where r.id = :id and r.clearedAt is null and r.benchmarkProtected = false
              and r.queuedGateId is null
            """)
    int markCleared(@Param("id") UUID id, @Param("clearedAt") Instant clearedAt);

    List<RunEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    @Query("""
            select r
            from RunEntity r
            where exists (
                select 1
                from Project p
                where p.id = r.projectId
                  and p.teamId = :teamId
            )
            order by r.createdAt desc
            """)
    List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(@Param("teamId") UUID teamId);

    @Query("""
            select r
            from RunEntity r
            where exists (
                select 1
                from Project p
                where p.id = r.projectId
                  and p.teamId = :teamId
            )
            order by r.createdAt desc
            """)
    List<RunEntity> findByProjectTeamIdOrderByCreatedAtDesc(@Param("teamId") UUID teamId, Pageable pageable);

    @Query("""
            select r
            from RunEntity r
            where r.id = :runId
              and exists (
                  select 1
                  from Project p
                  where p.id = r.projectId
                    and p.teamId = :teamId
              )
            """)
    Optional<RunEntity> findByIdAndProjectTeamId(@Param("runId") UUID runId, @Param("teamId") UUID teamId);

    long countByStatusIn(Collection<RunStatus> statuses);

    @Query("""
            select count(r)
            from RunEntity r
            where r.status in :statuses
              and exists (
                  select 1
                  from Project p
                  where p.id = r.projectId
                    and p.teamId = :teamId
              )
            """)
    long countByStatusInAndProjectTeamId(
            @Param("statuses") Collection<RunStatus> statuses,
            @Param("teamId") UUID teamId
    );

    long countByStatusInAndCreatedAtGreaterThanEqual(Collection<RunStatus> statuses, Instant createdAt);

    @Query("""
            select count(r)
            from RunEntity r
            where r.status in :statuses
              and r.createdAt >= :createdAt
              and exists (
                  select 1
                  from Project p
                  where p.id = r.projectId
                    and p.teamId = :teamId
              )
            """)
    long countByStatusInAndCreatedAtGreaterThanEqualAndProjectTeamId(
            @Param("statuses") Collection<RunStatus> statuses,
            @Param("createdAt") Instant createdAt,
            @Param("teamId") UUID teamId
    );

    boolean existsByProjectIdAndTargetBranchAndStatusIn(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    );

    @Query("""
            select r
            from RunEntity r
            where r.projectId = :projectId
              and r.targetBranch = :targetBranch
              and r.status in :statuses
              and r.flowCanonicalName not like 'benchmark:%'
              and r.launchSource <> ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
              and r.debugMode = false
            order by r.createdAt desc, r.id desc
            """)
    List<RunEntity> findActiveNonBenchmarkNonDebugRunsByProjectBranchAndStatuses(
            @Param("projectId") UUID projectId,
            @Param("targetBranch") String targetBranch,
            @Param("statuses") Collection<RunStatus> statuses,
            Pageable pageable
    );

    List<RunEntity> findByCreatedAtBeforeOrderByCreatedAtAsc(Instant createdAt);

    String LAST_ACTIVITY = """
            GREATEST(r.created_at, r.queued_at, r.started_at, r.finished_at,
                (SELECT MAX(a.event_time) FROM audit_events a WHERE a.run_id = r.id))
            """;

    // H2 exposes native UUID projections as byte arrays; select text for the result only.
    interface RetentionRow {
        String getRunId();
        Object getLastActivity();
    }

    @Query(value = """
            SELECT CAST(id AS VARCHAR) AS "runId", last_activity AS "lastActivity" FROM (
                SELECT r.id, """ + LAST_ACTIVITY + """
                    AS last_activity
                FROM runs r
                WHERE r.created_at < :cutoff AND NOT r.benchmark_protected
                    AND r.external_gate_retry_reserved_at IS NULL
                    AND (r.status IN ('COMPLETED', 'FAILED', 'CANCELLED') OR (r.status = 'CRASHED' AND (
                        r.error_code IN (:nonRecoverableErrors) OR EXISTS (
                            SELECT 1 FROM run_external_gate_binding b
                            JOIN external_adapter_config a ON a.id = b.adapter_id
                            WHERE b.run_id = r.id AND a.deleted_at IS NOT NULL))))
                    AND NOT EXISTS (SELECT 1 FROM debug_continuations d
                        WHERE d.run_id = r.id AND d.status <> 'COMMITTED')
                    AND NOT EXISTS (SELECT 1 FROM failure_snapshot_operations s
                        WHERE s.run_id = r.id AND s.has_unresolved_local_snapshot)
            ) candidates
            WHERE last_activity < :cutoff
                AND (NOT :hasCursor OR (last_activity, id) > (:afterActivity, :afterId))
            ORDER BY last_activity, id LIMIT :limit
            """, nativeQuery = true)
    List<RetentionRow> findRetentionCandidates(@Param("cutoff") Instant cutoff,
            @Param("nonRecoverableErrors") Collection<String> nonRecoverableErrors,
            @Param("hasCursor") boolean hasCursor, @Param("afterActivity") Instant afterActivity,
            @Param("afterId") UUID afterId, @Param("limit") int limit);

    @Query(value = "SELECT " + LAST_ACTIVITY + " FROM runs r WHERE r.id = :runId", nativeQuery = true)
    Object findLastActivity(@Param("runId") UUID runId);

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId, Pageable pageable);

    @Query("""
            select r
            from RunEntity r
            where r.projectId = :projectId
              and exists (
                  select 1
                  from Project p
                  where p.id = r.projectId
                    and p.teamId = :teamId
              )
            order by r.createdAt desc
            """)
    List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(
            @Param("projectId") UUID projectId,
            @Param("teamId") UUID teamId
    );

    @Query("""
            select r
            from RunEntity r
            where r.projectId = :projectId
              and exists (
                  select 1
                  from Project p
                  where p.id = r.projectId
                    and p.teamId = :teamId
              )
            order by r.createdAt desc
            """)
    List<RunEntity> findByProjectIdAndProjectTeamIdOrderByCreatedAtDesc(
            @Param("projectId") UUID projectId,
            @Param("teamId") UUID teamId,
            Pageable pageable
    );

    @Query("""
            select r
            from RunEntity r
            where r.projectId = :projectId
              and r.status = ru.hgd.sdlc.domain.execution.RunStatus.COMPLETED
              and r.debugMode = false
              and r.launchSource <> ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
              and r.flowCanonicalName not like 'benchmark:%'
              and r.finishedAt is not null
              and r.finishedAt >= :finishedFromInclusive
              and r.finishedAt < :finishedToExclusive
            order by r.finishedAt desc
            """)
    List<RunEntity> findCompletedProductionByProjectIdAndFinishedAtBetween(
            @Param("projectId") UUID projectId,
            @Param("finishedFromInclusive") Instant finishedFromInclusive,
            @Param("finishedToExclusive") Instant finishedToExclusive
    );

    List<RunEntity> findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            Pageable pageable
    );

    @Query("""
            select r
            from RunEntity r
            where r.flowCanonicalName = :flowCanonicalName
              and r.debugMode = :debugMode
              and exists (
                  select 1
                  from Project p
                  where p.id = r.projectId
                    and p.teamId = :teamId
              )
            order by r.createdAt desc
            """)
    List<RunEntity> findByFlowCanonicalNameAndDebugModeAndProjectTeamIdOrderByCreatedAtDesc(
            @Param("flowCanonicalName") String flowCanonicalName,
            @Param("debugMode") boolean debugMode,
            @Param("teamId") UUID teamId,
            Pageable pageable
    );

    @Query("""
            select (count(r) > 0)
            from RunEntity r
            where r.scheduleId = :scheduleId
              and r.status in :statuses
            """)
    boolean existsActiveByScheduleIdAndStatuses(
            @Param("scheduleId") UUID scheduleId,
            @Param("statuses") Collection<RunStatus> statuses
    );

    Optional<RunEntity> findFirstByScheduleIdOrderByCreatedAtDesc(UUID scheduleId);

    @Modifying
    @Query("delete from RunEntity r where r.id in :runIds")
    void deleteByIdIn(@Param("runIds") Collection<UUID> runIds);

    // деталь сьюта читает только токены судейских ранов — без жирных TEXT-колонок RunEntity
    @Query("""
            select r.id as id, r.tokenUsageJson as tokenUsageJson
            from RunEntity r
            where r.id in :ids
            """)
    List<RunTokenUsage> findTokenUsageByIdIn(@Param("ids") Collection<UUID> ids);

    interface RunTokenUsage {
        UUID getId();

        String getTokenUsageJson();
    }
}
