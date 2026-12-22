package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadState;
import ru.hgd.sdlc.application.execution.event.RunProjection;
import ru.hgd.sdlc.application.execution.event.RunProjectionFilter;
import ru.hgd.sdlc.application.execution.port.in.RunEventProjectionQuery;
import ru.hgd.sdlc.application.execution.service.RunReadQueryService;
import ru.hgd.sdlc.domain.shared.util.SecretText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Compact JDBC read model. Child projections are fetched by Run IDs, never per subscriber. */
public class RunEventProjectionQueryImpl implements RunEventProjectionQuery {
    private static final int CHILD_LIMIT = 200;
    private static final int MAX_BATCH = 200;
    private static final String RUNS = """
            FROM runs r
            LEFT JOIN projects p ON p.id = r.project_id
            LEFT JOIN run_read_revisions rev ON rev.run_id = r.id
            """;
    private static final String RUN_COLUMNS = """
            SELECT r.id AS run_id, r.project_id, p.name AS project_name, p.team_id,
                   rev.revision AS read_revision, rev.read_state_json, r.status, r.current_node_id,
                   r.queued_reason, r.queued_gate_id, r.created_at, r.started_at, r.finished_at,
                   r.cleared_at, r.created_by, r.flow_canonical_name, r.launch_source,
                   r.debug_mode, r.target_branch, r.work_branch, r.publish_mode, r.publish_status,
                   r.publish_error_step, r.error_code, r.worker_id, r.resource_version,
                   SUBSTRING(r.feature_request, 1, 200) AS feature_request_preview
            """;
    private static final String RUN_ORDER = " ORDER BY r.created_at DESC, r.id DESC";
    private static final List<String> OPEN_GATE_STATUSES = RunReadQueryService.OPEN_GATE_STATUSES.stream()
            .map(Enum::name).toList();

    private final NamedParameterJdbcTemplate jdbc;

    public RunEventProjectionQueryImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot snapshot(RunProjectionFilter filter, UUID teamId) {
        var selection = selection(filter, teamId);
        var params = selection.parameters();
        String sql = RUN_COLUMNS + RUNS + selection.where() + RUN_ORDER;
        Counts counts = null;
        if (!filter.detail()) {
            counts = counts(selection);
            sql += " LIMIT :size OFFSET :offset";
            params.addValue("size", filter.size()).addValue("offset", (long) filter.page() * filter.size());
        }
        return new Snapshot(read(sql, params, filter.detail()), counts);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ScopedProjection> changedRuns(Collection<UUID> ids, boolean includeAttempts) {
        if (ids.isEmpty()) {
            return List.of();
        }
        if (ids.size() > MAX_BATCH) {
            throw new IllegalArgumentException("Run event projection batch exceeds " + MAX_BATCH);
        }
        return read(RUN_COLUMNS + RUNS + " WHERE r.id IN (:runIds)" + RUN_ORDER,
                new MapSqlParameterSource("runIds", ids), includeAttempts);
    }

    private List<ScopedProjection> read(String sql, MapSqlParameterSource parameters, boolean includeAttempts) {
        List<ScopedProjection> rows = jdbc.query(sql, parameters, (rs, row) -> readRun(rs));
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = rows.stream().map(row -> row.projection().runId()).toList();
        Map<UUID, RunProjection.Gate> gates = gates(ids);
        Map<UUID, List<RunProjection.Attempt>> attempts = includeAttempts ? attempts(ids) : Map.of();
        Map<UUID, List<RunProjection.Repository>> repositories = repositories(ids);
        Map<UUID, Long> auditCounts = includeAttempts ? auditCounts(ids) : Map.of();
        return rows.stream().map(row -> {
            UUID id = row.projection().runId();
            List<RunProjection.Attempt> nodes = attempts.getOrDefault(id, List.of());
            List<RunProjection.Repository> repos = repositories.getOrDefault(id, List.of());
            return new ScopedProjection(row.projection().withChildren(gates.get(id),
                    includeAttempts ? bounded(nodes) : null, includeAttempts ? nodes.size() <= CHILD_LIMIT : null,
                    bounded(repos), repos.size() <= CHILD_LIMIT, includeAttempts ? auditCounts.getOrDefault(id, 0L) : null), row.teamId());
        }).toList();
    }

    private Counts counts(Selection selection) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT r.status, COUNT(*) AS status_count " + RUNS + selection.where() + " GROUP BY r.status",
                selection.parameters(), rs -> {
                    counts.put(rs.getString("status"), rs.getLong("status_count"));
                });
        return new Counts(counts.values().stream().mapToLong(Long::longValue).sum(), Map.copyOf(counts));
    }

    private Map<UUID, RunProjection.Gate> gates(List<UUID> ids) {
        Map<UUID, RunProjection.Gate> result = new HashMap<>();
        jdbc.query("""
                SELECT run_id, id, node_execution_id, node_id, gate_kind, status, assignee_role,
                       opened_at, closed_at, resource_version
                FROM (
                    SELECT run_id, id, node_execution_id, node_id, gate_kind, status, assignee_role,
                           opened_at, closed_at, resource_version,
                           ROW_NUMBER() OVER (PARTITION BY run_id ORDER BY opened_at DESC, id DESC) AS row_rank
                    FROM gate_instances
                    WHERE run_id IN (:ids) AND status IN (:statuses)
                ) ranked WHERE row_rank = 1
                """, new MapSqlParameterSource("ids", ids).addValue("statuses", OPEN_GATE_STATUSES), rs -> {
            result.put(uuid(rs, "run_id"), new RunProjection.Gate(uuid(rs, "id"), uuid(rs, "node_execution_id"),
                    rs.getString("node_id"), rs.getString("gate_kind"), rs.getString("status"),
                    rs.getString("assignee_role"), instant(rs, "opened_at"), instant(rs, "closed_at"),
                    rs.getLong("resource_version")));
        });
        return result;
    }

    private Map<UUID, List<RunProjection.Attempt>> attempts(List<UUID> ids) {
        Map<UUID, List<RunProjection.Attempt>> result = new HashMap<>();
        jdbc.query("""
                SELECT run_id, id, node_id, node_kind, attempt_no, status, current_line, started_at,
                       finished_at, error_code, requested_model, effective_model, resource_version
                FROM (
                    SELECT run_id, id, node_id, node_kind, attempt_no, status, current_line, started_at,
                           finished_at, error_code, requested_model, effective_model, resource_version,
                           ROW_NUMBER() OVER (PARTITION BY run_id ORDER BY started_at DESC, id DESC) AS row_rank
                    FROM node_executions WHERE run_id IN (:ids)
                ) ranked WHERE row_rank <= :childLimit
                ORDER BY run_id, row_rank
                """, childParams(ids), rs -> {
            UUID id = uuid(rs, "run_id");
            result.computeIfAbsent(id, ignored -> new ArrayList<>()).add(new RunProjection.Attempt(
                    uuid(rs, "id"), rs.getString("node_id"), rs.getString("node_kind"), rs.getInt("attempt_no"),
                    rs.getString("status"), rs.getObject("current_line", Boolean.class), instant(rs, "started_at"),
                    instant(rs, "finished_at"), SecretText.redactOutput(rs.getString("error_code")), rs.getString("requested_model"),
                    rs.getString("effective_model"), rs.getLong("resource_version")));
        });
        return result;
    }

    private Map<UUID, Long> auditCounts(List<UUID> ids) {
        Map<UUID, Long> result = new HashMap<>();
        jdbc.query("SELECT run_id, COUNT(*) AS audit_count FROM audit_events WHERE run_id IN (:ids) GROUP BY run_id",
                new MapSqlParameterSource("ids", ids), rs -> {
                    result.put(uuid(rs, "run_id"), rs.getLong("audit_count"));
                });
        return result;
    }

    private Map<UUID, List<RunProjection.Repository>> repositories(List<UUID> ids) {
        Map<UUID, List<RunProjection.Repository>> result = new HashMap<>();
        jdbc.query("""
                SELECT run_id, alias, publish_status, push_status, pr_status, publish_commit_sha,
                       pr_number, resource_version
                FROM (
                    SELECT run_id, alias, publish_status, push_status, pr_status, publish_commit_sha,
                           pr_number, resource_version,
                           ROW_NUMBER() OVER (PARTITION BY run_id ORDER BY selection_order, alias) AS row_rank
                    FROM run_repositories WHERE run_id IN (:ids)
                ) ranked WHERE row_rank <= :childLimit
                ORDER BY run_id, row_rank
                """, childParams(ids), rs -> {
            result.computeIfAbsent(uuid(rs, "run_id"), ignored -> new ArrayList<>()).add(new RunProjection.Repository(
                    rs.getString("alias"), rs.getString("publish_status"), rs.getString("push_status"),
                    rs.getString("pr_status"), rs.getString("publish_commit_sha"), rs.getObject("pr_number", Integer.class),
                    rs.getLong("resource_version")));
        });
        return result;
    }

    private static MapSqlParameterSource childParams(List<UUID> ids) {
        return new MapSqlParameterSource("ids", ids).addValue("childLimit", CHILD_LIMIT + 1);
    }

    private static <T> List<T> bounded(List<T> items) {
        return List.copyOf(items.subList(0, Math.min(items.size(), CHILD_LIMIT)));
    }

    private static ScopedProjection readRun(ResultSet rs) throws SQLException {
        UUID runId = uuid(rs, "run_id");
        Long revision = rs.getObject("read_revision", Long.class);
        var sections = RunReadState.read(runId, revision, rs.getString("read_state_json"))
                .map(state -> {
                    var values = state.sectionRevisions();
                    return new RunProjection.SectionRevisions(1, values.get("gate"), values.get("audit"),
                            values.get("externalGate"), values.get("outboundHooks"), values.get("pullRequests"));
                }).orElse(null);
        return new ScopedProjection(new RunProjection(1, runId, uuid(rs, "project_id"),
                rs.getString("project_name"), revision == null ? 0L : revision, rs.getString("status"),
                rs.getString("current_node_id"), rs.getString("queued_reason"), uuid(rs, "queued_gate_id"),
                instant(rs, "created_at"), instant(rs, "started_at"), instant(rs, "finished_at"),
                instant(rs, "cleared_at"), rs.getString("created_by"), rs.getString("flow_canonical_name"),
                rs.getString("launch_source"), rs.getBoolean("debug_mode"), rs.getString("target_branch"),
                rs.getString("work_branch"), rs.getString("publish_mode"), rs.getString("publish_status"),
                rs.getString("publish_error_step"), SecretText.redactOutput(rs.getString("error_code")), rs.getString("worker_id"),
                rs.getString("feature_request_preview"), rs.getLong("resource_version"), null, null, null, null, List.of(), true,
                sections, null),
                uuid(rs, "team_id"));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    // Keep filters aligned with RunRepositoryImpl's public REST list and count queries.
    private static Selection selection(RunProjectionFilter filter, UUID teamId) {
        var conditions = new ArrayList<String>();
        var parameters = new MapSqlParameterSource();
        addEquals(conditions, parameters, "p.team_id", "teamId", teamId);
        addEquals(conditions, parameters, "r.created_by", "createdBy", filter.createdBy());
        addEquals(conditions, parameters, "r.debug_mode", "debugMode", filter.debugMode());
        addEquals(conditions, parameters, "r.flow_canonical_name", "flowCanonicalName", filter.flowCanonicalName());
        addIn(conditions, parameters, "r.id", "runIds", filter.runIds());
        addIn(conditions, parameters, "r.project_id", "projectIds", filter.projectIds());
        addIn(conditions, parameters, "r.status", "statuses", filter.statuses().stream().map(Enum::name).toList());
        if (filter.search() != null && !filter.search().isBlank()) {
            addSearch(conditions, parameters, filter.search().trim());
        }
        return new Selection(conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions), parameters);
    }

    private static void addEquals(List<String> conditions, MapSqlParameterSource parameters,
                                  String column, String name, Object value) {
        if (value != null) {
            conditions.add(column + " = :" + name);
            parameters.addValue(name, value);
        }
    }

    private static void addIn(List<String> conditions, MapSqlParameterSource parameters,
                              String column, String name, Collection<?> values) {
        if (!values.isEmpty()) {
            conditions.add(column + " IN (:" + name + ")");
            parameters.addValue(name, values);
        }
    }

    private static void addSearch(List<String> conditions, MapSqlParameterSource parameters, String search) {
        String pattern = "%" + search.toLowerCase(Locale.ROOT).replace("\\", "\\\\")
                .replace("%", "\\%").replace("_", "\\_") + "%";
        parameters.addValue("search", pattern);
        var alternatives = new ArrayList<String>();
        for (String column : List.of("r.flow_canonical_name", "r.target_branch", "r.work_branch", "r.current_node_id",
                "r.created_by", "r.status", "r.publish_status", "p.name")) {
            alternatives.add("LOWER(" + column + ") LIKE :search ESCAPE '\\'");
        }
        try {
            UUID id = UUID.fromString(search);
            alternatives.add("r.id = :searchRunId");
            parameters.addValue("searchRunId", id);
        } catch (IllegalArgumentException notUuid) {
            // Text search still applies to every other searchable field.
        }
        conditions.add("(" + String.join(" OR ", alternatives) + ")");
    }

    private record Selection(String where, MapSqlParameterSource parameters) {}
}
