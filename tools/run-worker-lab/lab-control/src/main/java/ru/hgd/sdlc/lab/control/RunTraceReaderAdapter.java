package ru.hgd.sdlc.lab.control;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RunTraceReaderAdapter {
    private static final String TRANSACTION_LOCKS = """
            SELECT coalesce(json_agg(json_build_object('target', target, 'mode', mode, 'held_ms', held_ms)
                                     ORDER BY acquired_at, target, mode), '[]')
            FROM run_worker_trace_lock WHERE transaction_id=t.transaction_id
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ObservationReaderAdapter observations;

    public RunTraceReaderAdapter(JdbcTemplate jdbc, ObjectMapper json, ObservationReaderAdapter observations) {
        this.jdbc = jdbc;
        this.json = json;
        this.observations = observations;
    }

    public List<Map<String, Object>> runs() {
        if (!observations.schemaReady()) return List.of();
        return jdbc.queryForList("""
                SELECT id, worker_id, status, current_node_id FROM runs ORDER BY created_at DESC, id LIMIT 100
                """);
    }

    public List<Map<String, Object>> events(UUID runId) {
        return jdbc.queryForList("""
                SELECT * FROM (
                    SELECT seq, event, condition, at, worker_id,
                           coalesce(after_row->>'gate_id',after_row->>'pending_gate_id',
                                    CASE WHEN event LIKE 'gate_instances.%' THEN after_row->>'id' END) AS gate_id,
                           coalesce(after_row->>'node_execution_id',
                                    CASE WHEN event LIKE 'node_executions.%' THEN after_row->>'id' END) AS node_execution_id,
                           coalesce(after_row->>'agent_session_id',after_row->'evidence'->>'session_id') AS acp_session_id,
                           after_row->>'assignment_version' AS assignment_version
                    FROM run_worker_trace WHERE run_id=? ORDER BY seq DESC LIMIT 1000
                ) history ORDER BY seq
                """, runId);
    }

    public List<Map<String, Object>> recentChanges(UUID runId) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass('run_worker_trace_lock') IS NOT NULL", Boolean.class))) {
            return List.of();
        }
        var changes = jdbc.queryForList("""
                WITH recent AS (
                    SELECT seq, transaction_id FROM run_worker_trace
                    WHERE after_row IS NOT NULL AND (?::uuid IS NULL OR run_id=?)
                    ORDER BY seq DESC LIMIT 40
                ), included AS (
                    SELECT seq FROM recent WHERE transaction_id IS NULL
                    UNION ALL
                    SELECT t.seq FROM run_worker_trace t
                    JOIN (SELECT DISTINCT transaction_id FROM recent) tx USING (transaction_id)
                    WHERE t.after_row IS NOT NULL AND (?::uuid IS NULL OR t.run_id=?)
                )
                SELECT t.seq, t.run_id, t.at, t.worker_id, t.event, t.transaction_id,
                       coalesce(t.after_row->>'status', t.after_row->>'state', t.after_row->>'effect_kind',
                                t.after_row->>'artifact_key', t.after_row->>'alias') AS value,
                       (%s)::text AS locks
                FROM included JOIN run_worker_trace t USING (seq)
                ORDER BY t.seq DESC
                """.formatted(TRANSACTION_LOCKS), runId, runId, runId, runId);
        for (var change : changes) {
            change.put("locks", parse((String) change.get("locks")));
        }
        return changes;
    }

    public Optional<JsonNode> snapshot(UUID runId, long seq) {
        return jdbc.query("""
                SELECT json_build_object('before',before_row,'after',after_row,'condition',condition,
                                         'transaction_id',transaction_id,'locks',(%s))::text
                FROM run_worker_trace t WHERE run_id=? AND seq=?
                """.formatted(TRANSACTION_LOCKS), (row, index) -> parse(row.getString(1)), runId, seq).stream().findFirst();
    }

    private JsonNode parse(String snapshot) {
        try {
            return json.readTree(snapshot);
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Stored Run observation is invalid", malformed);
        }
    }
}
