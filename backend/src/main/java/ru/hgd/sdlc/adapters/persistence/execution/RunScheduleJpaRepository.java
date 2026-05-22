package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunScheduleJpaRepository extends JpaRepository<RunScheduleEntity, UUID> {
    List<RunScheduleEntity> findAllByOrderByCreatedAtDesc();

    @Query("""
            select s
            from RunScheduleEntity s
            where exists (
                select 1
                from Project p
                where p.id = s.projectId
                  and p.teamId = :teamId
            )
            order by s.createdAt desc
            """)
    List<RunScheduleEntity> findByProjectTeamIdOrderByCreatedAtDesc(@Param("teamId") UUID teamId);

    @Query("""
            select s
            from RunScheduleEntity s
            where s.id = :scheduleId
              and exists (
                  select 1
                  from Project p
                  where p.id = s.projectId
                    and p.teamId = :teamId
              )
            """)
    Optional<RunScheduleEntity> findByIdAndProjectTeamId(@Param("scheduleId") UUID scheduleId, @Param("teamId") UUID teamId);

    List<RunScheduleEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<RunScheduleEntity> findByLastRunIdIn(Collection<UUID> runIds);

    List<RunScheduleEntity> findByStatusAndNextFireAtLessThanEqualOrderByNextFireAtAsc(
            RunScheduleStatus status,
            Instant now,
            Pageable pageable
    );

    List<RunScheduleEntity> findByStatusAndQueueOnePendingTrueOrderByUpdatedAtAsc(
            RunScheduleStatus status,
            Pageable pageable
    );

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update RunScheduleEntity s
            set s.lastRunStatus = :lastRunStatus,
                s.updatedAt = :updatedAt
            where s.id = :scheduleId
              and s.lastRunId = :runId
            """)
    int updateLastRunStatusIfLastRunMatches(
            @Param("scheduleId") UUID scheduleId,
            @Param("runId") UUID runId,
            @Param("lastRunStatus") String lastRunStatus,
            @Param("updatedAt") Instant updatedAt
    );
}
