package ru.hgd.sdlc.adapters.persistence.analytics;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import ru.hgd.sdlc.application.analytics.port.out.AnalyticsRunRepository;
import ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile;
import ru.hgd.sdlc.application.analytics.result.AnalyticsInterventionCounts;
import ru.hgd.sdlc.application.analytics.result.AnalyticsNodeTokenUsage;
import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Analytics-owned SQL read model. No operational entity or repository is exposed to analytics. */
public class AnalyticsRunJdbcRepository implements AnalyticsRunRepository {
    private static final String FINISHED_RUNS = """
            SELECT id,project_id,created_by,flow_canonical_name,status,started_at,finished_at,
                token_usage_json,error_code,launch_source,schedule_id
            FROM runs r
            WHERE r.project_id IN (:projectIds) AND r.debug_mode = false
                AND r.launch_source <> 'BENCHMARK' AND r.flow_canonical_name NOT LIKE 'benchmark:%'
                AND r.status IN ('COMPLETED','FAILED','CRASHED','CANCELLED')
                AND r.finished_at >= :from AND r.finished_at < :to
            """;
    private static final RowMapper<AnalyticsRun> RUN = (row, index) -> new AnalyticsRun(
            row.getObject("id", UUID.class), row.getObject("project_id", UUID.class), row.getString("created_by"),
            row.getString("flow_canonical_name"), AnalyticsRun.Status.valueOf(row.getString("status")),
            timestamp(row, "started_at"), timestamp(row, "finished_at"), row.getString("token_usage_json"),
            row.getString("error_code"), row.getString("launch_source"), row.getObject("schedule_id", UUID.class));

    private final NamedParameterJdbcTemplate jdbc;

    public AnalyticsRunJdbcRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public List<AnalyticsNodeTokenUsage> findAiNodeTokenUsage(Collection<UUID> runIds) {
        if (runIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT run_id,token_usage_json FROM node_executions
                WHERE run_id IN (:ids) AND lower(node_kind)='ai'
                """, Map.of("ids", runIds), (row, index) -> new AnalyticsNodeTokenUsage(
                row.getObject("run_id", UUID.class), row.getString("token_usage_json")));
    }

    @Override public List<AnalyticsRun> findFinished(Collection<UUID> projectIds, Instant from, Instant to) {
        if (projectIds.isEmpty()) return List.of();
        return jdbc.query(FINISHED_RUNS + " ORDER BY r.finished_at DESC, r.id", parameters(projectIds, from, to), RUN);
    }

    @Override public List<AnalyticsRun> findFinishedManualByUsername(Collection<UUID> projectIds, Instant from,
            Instant to, String username) {
        if (projectIds.isEmpty()) return List.of();
        var params = new HashMap<>(parameters(projectIds, from, to));
        params.put("username", username);
        return jdbc.query(FINISHED_RUNS + """
                AND r.created_by=:username AND r.schedule_id IS NULL
                AND r.launch_source NOT IN ('SCHEDULE','EXTERNAL_API')
                ORDER BY r.finished_at DESC, r.id
                """, params, RUN);
    }

    @Override public List<AnalyticsTimingInterval> findAiNodeIntervals(Collection<UUID> runIds) {
        if (runIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT run_id,started_at,finished_at,clarification_active_millis FROM node_executions
                WHERE run_id IN (:ids) AND lower(node_kind)='ai'
                """, Map.of("ids", runIds), (row, index) -> new AnalyticsTimingInterval(
                row.getObject("run_id", UUID.class), timestamp(row, "started_at"), timestamp(row, "finished_at"),
                row.getObject("clarification_active_millis", Long.class)));
    }

    @Override public List<AnalyticsTimingInterval> findHumanWaitIntervals(Collection<UUID> runIds) {
        if (runIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT run_id,opened_at,closed_at FROM gate_instances
                WHERE run_id IN (:ids) AND gate_kind IN ('HUMAN_INPUT','HUMAN_APPROVAL','AI_CLARIFICATION')
                """, Map.of("ids", runIds), (row, index) -> new AnalyticsTimingInterval(
                row.getObject("run_id", UUID.class), timestamp(row, "opened_at"), timestamp(row, "closed_at")));
    }

    @Override public List<AnalyticsInterventionCounts> findInterventionCounts(Collection<UUID> runIds) {
        if (runIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT run_id, SUM(CASE WHEN event_type='gate_rework_requested' THEN 1 ELSE 0 END) AS reworks,
                    SUM(CASE WHEN event_type='human_takeover_completed' THEN 1 ELSE 0 END) AS takeovers
                FROM audit_events WHERE run_id IN (:ids)
                    AND event_type IN ('gate_rework_requested','human_takeover_completed')
                GROUP BY run_id
                """, Map.of("ids", runIds), (row, index) -> new AnalyticsInterventionCounts(
                row.getObject("run_id", UUID.class), row.getLong("reworks"), row.getLong("takeovers")));
    }

    @Override public List<AnalyticsHumanWaitPercentile> findHumanWaitPercentiles(Collection<UUID> runIds) {
        if (runIds.isEmpty()) return List.of();
        return jdbc.query("""
                WITH human_wait_runs AS (
                    SELECT r.id, p.team_id, r.created_by AS username,
                        (r.schedule_id IS NOT NULL OR r.launch_source IN ('SCHEDULE','EXTERNAL_API')) AS automated,
                        avg(extract(epoch from (g.closed_at - g.opened_at)) / 60.0) AS average_minutes
                    FROM runs r JOIN projects p ON p.id=r.project_id JOIN gate_instances g ON g.run_id=r.id
                    WHERE r.id IN (:ids) AND g.gate_kind IN ('HUMAN_INPUT','HUMAN_APPROVAL','AI_CLARIFICATION')
                      AND g.opened_at IS NOT NULL AND g.closed_at IS NOT NULL AND g.closed_at >= g.opened_at
                    GROUP BY r.id,p.team_id,r.created_by,r.schedule_id,r.launch_source
                )
                SELECT 'SUMMARY' AS scope_kind, cast(null as varchar) AS team_id, cast(null as varchar) AS username,
                    percentile_disc(0.9) WITHIN GROUP (ORDER BY average_minutes) AS p90 FROM human_wait_runs
                UNION ALL
                SELECT 'TEAM',cast(team_id as varchar),cast(null as varchar),
                    percentile_disc(0.9) WITHIN GROUP (ORDER BY average_minutes)
                    FROM human_wait_runs GROUP BY team_id
                UNION ALL
                SELECT 'MEMBER',cast(team_id as varchar),username,
                    percentile_disc(0.9) WITHIN GROUP (ORDER BY average_minutes)
                    FROM human_wait_runs WHERE NOT automated GROUP BY team_id,username
                UNION ALL
                SELECT 'AUTOMATION',cast(team_id as varchar),cast(null as varchar),
                    percentile_disc(0.9) WITHIN GROUP (ORDER BY average_minutes)
                    FROM human_wait_runs WHERE automated GROUP BY team_id
                """, Map.of("ids", runIds), (row, index) -> {
            String team = row.getString("team_id");
            Number value = (Number) row.getObject("p90");
            return new AnalyticsHumanWaitPercentile(row.getString("scope_kind"), team == null ? null : UUID.fromString(team),
                    row.getString("username"), value == null ? null : value.doubleValue());
        });
    }

    private static Map<String, Object> parameters(Collection<UUID> ids, Instant from, Instant to) {
        return Map.of("projectIds", ids, "from", from.atOffset(ZoneOffset.UTC), "to", to.atOffset(ZoneOffset.UTC));
    }

    private static Instant timestamp(ResultSet row, String column) throws SQLException {
        OffsetDateTime timestamp = row.getObject(column, OffsetDateTime.class);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
