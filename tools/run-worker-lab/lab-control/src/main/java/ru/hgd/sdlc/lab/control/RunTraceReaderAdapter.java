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
        if (!observations.schemaReady()) return List.of();
        return jdbc.queryForList("""
                SELECT seq, run_id, at, worker_id, event,
                       coalesce(after_row->>'status', after_row->>'state', after_row->>'effect_kind',
                                after_row->>'artifact_key', after_row->>'alias') AS value
                FROM run_worker_trace WHERE after_row IS NOT NULL AND (?::uuid IS NULL OR run_id=?)
                ORDER BY seq DESC LIMIT 40
                """, runId, runId);
    }

    public Optional<JsonNode> snapshot(UUID runId, long seq) {
        return jdbc.query("""
                SELECT json_build_object('before',before_row,'after',after_row,'condition',condition)::text
                FROM run_worker_trace WHERE run_id=? AND seq=?
                """, (row, index) -> parse(row.getString(1)), runId, seq).stream().findFirst();
    }

    private JsonNode parse(String snapshot) {
        try {
            return json.readTree(snapshot);
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Stored Run observation is invalid", malformed);
        }
    }
}
