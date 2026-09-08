package ru.hgd.sdlc.adapters.persistence.analytics;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.application.analytics.port.out.AnalyticsRunRepository;
import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;
import ru.hgd.sdlc.domain.execution.RunEntity;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AnalyticsRunJpaRepository extends Repository<RunEntity, UUID>, AnalyticsRunRepository {
    @Override
    @Query("""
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
            order by r.finishedAt desc, r.id
            """)
    List<AnalyticsRun> findFinished(@Param("projectIds") Collection<UUID> projectIds,
                                   @Param("from") Instant from, @Param("to") Instant to);

    @Override
    @Query("""
            select new ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval(
                execution.runId, execution.startedAt, execution.finishedAt)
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
                                    ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL)
            """)
    List<AnalyticsTimingInterval> findHumanWaitIntervals(@Param("runIds") Collection<UUID> runIds);
}
