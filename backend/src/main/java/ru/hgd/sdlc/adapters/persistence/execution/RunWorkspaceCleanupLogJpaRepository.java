package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface RunWorkspaceCleanupLogJpaRepository extends JpaRepository<RunWorkspaceCleanupLogEntity, UUID> {
    List<RunWorkspaceCleanupLogEntity> findTop100ByOrderByCleanedAtDescIdDesc();

    // лог рана без cleared_at — единственный источник для бэкфилла 099: не удаляем
    @Modifying
    @Query("""
            delete from RunWorkspaceCleanupLogEntity l
            where l.cleanedAt < :cutoff
              and not exists (
                  select 1 from RunEntity r
                  where r.id = l.runId
                    and r.clearedAt is null
              )
            """)
    void deleteExpiredForClearedRuns(@Param("cutoff") Instant cutoff);
}
