package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository.GateReviewerRow;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateInstanceJpaRepository extends JpaRepository<GateInstanceEntity, UUID> {
    @Query("select g.runId from GateInstanceEntity g where g.id = :id")
    Optional<UUID> findRunIdByGateId(@Param("id") UUID id);

    Optional<GateInstanceEntity> findByNodeExecutionIdAndClarificationTurn(UUID executionId, int turn);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select g from GateInstanceEntity g where g.id = :id")
    Optional<GateInstanceEntity> findByIdForShare(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from GateInstanceEntity g where g.id = :id")
    Optional<GateInstanceEntity> findByIdForUpdate(@Param("id") UUID id);

    @Query("""
            select g
            from GateInstanceEntity g
            where g.id = :gateId
              and exists (
                  select 1
                  from RunEntity r, Project p
                  where r.id = g.runId
                    and p.id = r.projectId
                    and p.teamId = :teamId
              )
            """)
    Optional<GateInstanceEntity> findByIdAndProjectTeamId(@Param("gateId") UUID gateId, @Param("teamId") UUID teamId);

    Optional<GateInstanceEntity> findFirstByRunIdAndStatusInOrderByOpenedAtDescIdDesc(
            UUID runId,
            Collection<GateStatus> statuses
    );

    String LATEST_GATE_PER_RUN = """
            where g.runId in :runIds
              and g.status in :statuses
              and not exists (
                  select 1
                  from GateInstanceEntity newer
                  where newer.runId = g.runId
                    and newer.status in :statuses
                    and (newer.openedAt > g.openedAt
                         or (newer.openedAt = g.openedAt and newer.id > g.id))
              )
            """;

    @Query("select g from GateInstanceEntity g " + LATEST_GATE_PER_RUN)
    List<GateInstanceEntity> findLatestByRunIdInAndStatusIn(
            @Param("runIds") Collection<UUID> runIds,
            @Param("statuses") Collection<GateStatus> statuses
    );

    @Query("""
            select new ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository$GateReviewerRow(
                g, s.reviewerRole, s.reviewerUserId
            )
            from GateInstanceEntity g
            left join GateReviewCycleEntity c on c.gateId = g.id
                and g.status = ru.hgd.sdlc.domain.execution.GateStatus.REVIEW_IN_PROGRESS
            left join GateReviewSlotEntity s on s.reviewCycleId = c.id
                and s.status in (ru.hgd.sdlc.domain.execution.GateReviewSlotStatus.PENDING,
                                 ru.hgd.sdlc.domain.execution.GateReviewSlotStatus.IN_PROGRESS)
            """ + LATEST_GATE_PER_RUN + "order by g.runId, s.reviewerRole")
    List<GateReviewerRow> findLatestWithPendingReviewers(
            @Param("runIds") Collection<UUID> runIds,
            @Param("statuses") Collection<GateStatus> statuses
    );

    long countByStatusIn(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByStatusInOrderByOpenedAtAsc(Collection<GateStatus> statuses);

    @Query("""
            select g
            from GateInstanceEntity g
            where g.status in :statuses
              and exists (
                  select 1
                  from RunEntity r, Project p
                  where r.id = g.runId
                    and p.id = r.projectId
                    and p.teamId = :teamId
              )
            order by g.openedAt asc
            """)
    List<GateInstanceEntity> findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(
            @Param("statuses") Collection<GateStatus> statuses,
            @Param("teamId") UUID teamId
    );

    List<GateInstanceEntity> findByRunIdOrderByOpenedAtDesc(UUID runId);

    List<GateInstanceEntity> findByRunIdInOrderByOpenedAtDesc(Collection<UUID> runIds);

    @Modifying
    @Query("delete from GateInstanceEntity g where g.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);
}
