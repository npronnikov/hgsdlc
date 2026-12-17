package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository.RunLastActivity;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuditEventJpaRepository extends JpaRepository<AuditEventEntity, UUID> {
    List<AuditEventEntity> findByRunIdOrderBySequenceNoAsc(UUID runId);

    List<AuditEventEntity> findByRunIdAndEventTypeInOrderBySequenceNoAsc(UUID runId, Collection<String> eventTypes);

    List<AuditEventEntity> findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(
            UUID runId, String eventType, long sequenceNo);

    List<AuditEventEntity> findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
            UUID runId, Collection<String> eventTypes, Collection<UUID> executionIds);

    Optional<AuditEventEntity> findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(
            UUID runId, String eventType, UUID executionId);

    List<AuditEventEntity> findByRunIdAndGateIdAndEventTypeOrderBySequenceNoAsc(
            UUID runId, UUID gateId, String eventType);

    long countByRunId(UUID runId);

    long countByEventTimeGreaterThanEqual(Instant eventTime);

    @Query("""
            select count(e)
            from AuditEventEntity e
            where e.eventTime >= :eventTime
              and exists (
                  select 1
                  from RunEntity r, Project p
                  where r.id = e.runId
                    and p.id = r.projectId
                    and p.teamId = :teamId
              )
            """)
    long countByEventTimeGreaterThanEqualAndProjectTeamId(
            @Param("eventTime") Instant eventTime,
            @Param("teamId") UUID teamId
    );

    Optional<AuditEventEntity> findByIdAndRunId(UUID id, UUID runId);

    Optional<AuditEventEntity> findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(UUID runId, String eventType);

    boolean existsByRunIdAndEventType(UUID runId, String eventType);

    @Modifying
    @Query("delete from AuditEventEntity e where e.runId in :runIds")
    void deleteByRunIdIn(@Param("runIds") Collection<UUID> runIds);

    @Query("""
            select new ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository$RunLastActivity(
                e.runId, max(e.eventTime)
            )
            from AuditEventEntity e
            group by e.runId
            """)
    List<RunLastActivity> findMaxEventTimeGroupedByRunId();

    @Query("SELECT e FROM AuditEventEntity e WHERE e.runId = :runId"
            + " AND (:nodeExecutionId IS NULL OR e.nodeExecutionId = :nodeExecutionId)"
            + " AND (:eventType IS NULL OR e.eventType = :eventType)"
            + " AND (:actorType IS NULL OR e.actorType = :actorType)"
            + " AND (:cursor IS NULL OR e.sequenceNo < :cursor)"
            + " ORDER BY e.sequenceNo DESC")
    List<AuditEventEntity> queryFiltered(
            @Param("runId") UUID runId,
            @Param("nodeExecutionId") UUID nodeExecutionId,
            @Param("eventType") String eventType,
            @Param("actorType") ActorType actorType,
            @Param("cursor") Long cursor,
            Pageable pageable
    );
}
