package ru.hgd.sdlc.runtime.infrastructure;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.runtime.domain.RunEntity;
import ru.hgd.sdlc.runtime.domain.RunStatus;

public interface RunRepository extends JpaRepository<RunEntity, UUID> {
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

    List<RunEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<RunEntity> findByFlowCanonicalNameAndDebugModeOrderByCreatedAtDesc(
            String flowCanonicalName,
            boolean debugMode,
            Pageable pageable
    );
}
