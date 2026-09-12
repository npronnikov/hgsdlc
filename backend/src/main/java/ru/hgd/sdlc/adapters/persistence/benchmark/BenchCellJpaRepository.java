package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.benchmark.BenchCellEntity;
import ru.hgd.sdlc.domain.benchmark.BenchCellStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BenchCellJpaRepository extends JpaRepository<BenchCellEntity, UUID> {
    List<BenchCellEntity> findBySuiteId(UUID suiteId);

    List<BenchCellEntity> findBySuiteIdIn(Collection<UUID> suiteIds);

    List<BenchCellEntity> findByStatusIn(Collection<BenchCellStatus> statuses);

    Optional<BenchCellEntity> findBySuiteIdAndId(UUID suiteId, UUID id);

    Optional<BenchCellEntity> findFirstByRunId(UUID runId);

    @Query("select c.runId from BenchCellEntity c where c.runId is not null")
    List<UUID> findRunIds();

    @Query("select c.judgeRunId from BenchCellEntity c where c.judgeRunId is not null")
    List<UUID> findJudgeRunIds();

    @Query("select distinct c.taskId from BenchCellEntity c")
    List<UUID> findTaskIds();

    @Modifying
    @Query("""
            update BenchCellEntity c
            set c.status = ru.hgd.sdlc.domain.benchmark.BenchCellStatus.RUNNING,
                c.resourceVersion = c.resourceVersion + 1
            where c.id = :id
              and c.status = ru.hgd.sdlc.domain.benchmark.BenchCellStatus.PENDING
            """)
    int casMarkRunning(@Param("id") UUID id);

    @Modifying
    @Query("""
            update BenchCellEntity c
            set c.runId = :runId,
                c.resourceVersion = c.resourceVersion + 1
            where c.id = :id
              and c.runId is null
              and c.status = ru.hgd.sdlc.domain.benchmark.BenchCellStatus.RUNNING
            """)
    int casLinkRun(@Param("id") UUID id, @Param("runId") UUID runId);

    @Modifying
    @Query("""
            update BenchCellEntity c
            set c.judgeRunId = :judgeRunId,
                c.resourceVersion = c.resourceVersion + 1
            where c.id = :id
              and c.judgeRunId is null
              and c.status = ru.hgd.sdlc.domain.benchmark.BenchCellStatus.EVALUATING
            """)
    int casLinkJudgeRun(@Param("id") UUID id, @Param("judgeRunId") UUID judgeRunId);

    @Modifying
    @Query("""
            update BenchCellEntity c
            set c.status = ru.hgd.sdlc.domain.benchmark.BenchCellStatus.SKIPPED,
                c.errorCode = :errorCode,
                c.resourceVersion = c.resourceVersion + 1
            where c.suiteId = :suiteId
              and c.status = ru.hgd.sdlc.domain.benchmark.BenchCellStatus.PENDING
            """)
    int casSkipPendingBySuiteId(@Param("suiteId") UUID suiteId, @Param("errorCode") String errorCode);
}
