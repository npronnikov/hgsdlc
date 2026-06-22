package ru.hgd.sdlc.application.execution.port.out;

import org.springframework.data.domain.Pageable;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRunRepository {
    Optional<RunEntity> findById(UUID id);

    RunEntity save(RunEntity run);

    List<RunEntity> saveAll(List<RunEntity> runs);

    List<RunEntity> findAllByOrderByCreatedAtDesc();

    List<RunEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    long countByStatusIn(Collection<RunStatus> statuses);

    long countByStatusInAndCreatedAtGreaterThanEqual(Collection<RunStatus> statuses, Instant createdAt);

    boolean existsByProjectIdAndTargetBranchAndStatusIn(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    );

    boolean existsActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
            UUID projectId,
            String targetBranch,
            Collection<RunStatus> statuses
    );

    List<RunEntity> findByStatusInOrderByCreatedAtAsc(Collection<RunStatus> statuses);

    List<RunEntity> findByCreatedAtBeforeOrderByCreatedAtAsc(Instant createdAt);

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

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

    boolean existsActiveByScheduleIdAndStatuses(UUID scheduleId, Collection<RunStatus> statuses);

    Optional<RunEntity> findFirstByScheduleIdOrderByCreatedAtDesc(UUID scheduleId);

    void deleteByIdIn(Collection<UUID> runIds);
}
