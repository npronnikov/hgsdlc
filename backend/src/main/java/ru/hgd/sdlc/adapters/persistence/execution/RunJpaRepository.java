package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunJpaRepository extends JpaRepository<RunEntity, UUID> {
    List<RunEntity> findAllByOrderByCreatedAtDesc();

    List<RunEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    long countByStatusIn(Collection<RunStatus> statuses);

    long countByStatusInAndCreatedAtGreaterThanEqual(Collection<RunStatus> statuses, Instant createdAt);

    boolean existsByProjectIdAndTargetBranchAndStatusIn(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    );

    @Query("""
            select (count(r) > 0)
            from RunEntity r
            where r.projectId = :projectId
              and r.targetBranch = :targetBranch
              and r.status in :statuses
              and r.flowCanonicalName not like 'benchmark:%'
              and r.debugMode = false
            """)
    boolean existsActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
            @Param("projectId") UUID projectId,
            @Param("targetBranch") String targetBranch,
            @Param("statuses") Collection<RunStatus> statuses
    );

    List<RunEntity> findByStatusInOrderByCreatedAtAsc(Collection<RunStatus> statuses);

    List<RunEntity> findByCreatedAtBeforeOrderByCreatedAtAsc(Instant createdAt);

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    @Query("""
            select r
            from RunEntity r
            where r.projectId = :projectId
              and r.status = ru.hgd.sdlc.domain.execution.RunStatus.COMPLETED
              and r.debugMode = false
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

    void deleteByIdIn(Collection<UUID> runIds);
}
