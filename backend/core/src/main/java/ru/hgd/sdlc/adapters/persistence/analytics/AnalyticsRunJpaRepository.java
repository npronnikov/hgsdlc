package ru.hgd.sdlc.adapters.persistence.analytics;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.application.analytics.port.out.AnalyticsRunRepository;
import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;
import ru.hgd.sdlc.application.analytics.result.AnalyticsInterventionCounts;
import ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.analytics.result.AnalyticsNodeTokenUsage;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AnalyticsRunJpaRepository extends Repository<RunEntity, UUID>, AnalyticsRunRepository {
    @Override
    @Query("""
            select new ru.hgd.sdlc.application.analytics.result.AnalyticsNodeTokenUsage(
                execution.runId, execution.tokenUsageJson)
            from NodeExecutionEntity execution
            where execution.runId in :runIds and lower(execution.nodeKind) = 'ai'
            """)
    List<AnalyticsNodeTokenUsage> findAiNodeTokenUsage(@Param("runIds") Collection<UUID> runIds);

    @Override
    default List<AnalyticsHumanWaitPercentile> findHumanWaitPercentiles(Collection<UUID> runIds) {
        return fetchHumanWaitPercentiles(runIds).stream().map(row -> new AnalyticsHumanWaitPercentile(
                row.getScopeKind(), row.getTeamId() == null ? null : UUID.fromString(row.getTeamId()), row.getUsername(), row.getP90())).toList();
    }

    interface HumanWaitPercentileRow {
        String getScopeKind();
        String getTeamId();
        String getUsername();
        Double getP90();
    }

    @Query(value = """
            with human_wait_runs as (
                select r.id, p.team_id, r.created_by as username,
                       (r.schedule_id is not null or r.launch_source in ('SCHEDULE', 'EXTERNAL_API')) as automated,
                       avg(extract(epoch from (g.closed_at - g.opened_at)) / 60.0) as average_minutes
                from runs r
                join projects p on p.id = r.project_id
                join gate_instances g on g.run_id = r.id
                where r.id in (:runIds) and g.gate_kind in ('HUMAN_INPUT', 'HUMAN_APPROVAL', 'AI_CLARIFICATION')
                  and g.opened_at is not null and g.closed_at is not null
                  and g.closed_at >= g.opened_at
                group by r.id, p.team_id, r.created_by, r.schedule_id, r.launch_source
            )
            select 'SUMMARY' as "scopeKind", cast(null as varchar) as "teamId", cast(null as varchar) as username,
                   percentile_disc(0.9) within group (order by average_minutes) as p90
            from human_wait_runs
            union all
            select 'TEAM', cast(team_id as varchar), cast(null as varchar),
                   percentile_disc(0.9) within group (order by average_minutes)
            from human_wait_runs group by team_id
            union all
            select 'MEMBER', cast(team_id as varchar), username,
                   percentile_disc(0.9) within group (order by average_minutes)
            from human_wait_runs where not automated group by team_id, username
            union all
            select 'AUTOMATION', cast(team_id as varchar), cast(null as varchar),
                   percentile_disc(0.9) within group (order by average_minutes)
            from human_wait_runs where automated group by team_id
            """, nativeQuery = true)
    List<HumanWaitPercentileRow> fetchHumanWaitPercentiles(@Param("runIds") Collection<UUID> runIds);

    @Override
    @Query("""
            select new ru.hgd.sdlc.application.analytics.result.AnalyticsInterventionCounts(
                event.runId,
                sum(case when event.eventType = 'gate_rework_requested' then 1L else 0L end),
                sum(case when event.eventType = 'human_takeover_completed' then 1L else 0L end))
            from AuditEventEntity event
            where event.runId in :runIds
              and event.eventType in ('gate_rework_requested', 'human_takeover_completed')
            group by event.runId
            """)
    List<AnalyticsInterventionCounts> findInterventionCounts(@Param("runIds") Collection<UUID> runIds);

    String FINISHED_RUNS_QUERY = """
            select new ru.hgd.sdlc.application.analytics.result.AnalyticsRun(
                r.id, r.projectId, r.createdBy, r.flowCanonicalName, r.status,
                r.startedAt, r.finishedAt, r.tokenUsageJson, r.errorCode, r.launchSource, r.scheduleId)
            from RunEntity r
            where r.projectId in :projectIds
              and r.debugMode = false
              and r.launchSource <> ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
              and r.flowCanonicalName not like 'benchmark:%'
              and r.status in (ru.hgd.sdlc.domain.execution.RunStatus.COMPLETED,
                               ru.hgd.sdlc.domain.execution.RunStatus.FAILED,
                               ru.hgd.sdlc.domain.execution.RunStatus.CRASHED,
                               ru.hgd.sdlc.domain.execution.RunStatus.CANCELLED)
              and r.finishedAt >= :from and r.finishedAt < :to
            """;

    @Override
    @Query(FINISHED_RUNS_QUERY + """
            order by r.finishedAt desc, r.id
            """)
    List<AnalyticsRun> findFinished(@Param("projectIds") Collection<UUID> projectIds,
                                   @Param("from") Instant from, @Param("to") Instant to);

    @Override
    @Query(FINISHED_RUNS_QUERY + """
              and r.createdBy = :username
              and r.scheduleId is null
              and r.launchSource not in (ru.hgd.sdlc.domain.execution.RunLaunchSource.SCHEDULE,
                                         ru.hgd.sdlc.domain.execution.RunLaunchSource.EXTERNAL_API)
            order by r.finishedAt desc, r.id
            """)
    List<AnalyticsRun> findFinishedManualByUsername(@Param("projectIds") Collection<UUID> projectIds,
                                                    @Param("from") Instant from, @Param("to") Instant to,
                                                    @Param("username") String username);

    @Override
    @Query("""
            select new ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval(
                execution.runId, execution.startedAt, execution.finishedAt, execution.clarificationActiveMillis)
            from NodeExecutionEntity execution
            where execution.runId in :runIds
              and lower(execution.nodeKind) = 'ai'
            """)
    List<AnalyticsTimingInterval> findAiNodeIntervals(@Param("runIds") Collection<UUID> runIds);

    @Override
    @Query("""
            select new ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval(
                gate.runId, gate.openedAt, gate.closedAt)
            from GateInstanceEntity gate
            where gate.runId in :runIds
              and gate.gateKind in (ru.hgd.sdlc.domain.execution.GateKind.HUMAN_INPUT,
                                    ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL,
                                    ru.hgd.sdlc.domain.execution.GateKind.AI_CLARIFICATION)
            """)
    List<AnalyticsTimingInterval> findHumanWaitIntervals(@Param("runIds") Collection<UUID> runIds);
}
