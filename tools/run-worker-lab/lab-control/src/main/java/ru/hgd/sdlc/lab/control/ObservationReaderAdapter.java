package ru.hgd.sdlc.lab.control;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ObservationReaderAdapter {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final long staleMs;

    public ObservationReaderAdapter(JdbcTemplate jdbc, ObjectMapper json,
                                    @Value("${runtime.worker.heartbeat-stale-after:${lab.worker.stale-ms:120s}}")
                                    Duration heartbeatStaleAfter) {
        this.jdbc = jdbc;
        this.json = json;
        this.staleMs = heartbeatStaleAfter.toMillis();
    }

    public List<Map<String, Object>> workers() {
        if (!schemaReady()) return List.of();
        return jdbc.queryForList("""
                SELECT w.*,extract(epoch FROM clock_timestamp()-w.heartbeat_at) AS heartbeat_age,
                    w.ready AND w.heartbeat_at > clock_timestamp() - (? * interval '1 millisecond') AS available,
                    (SELECT revision FROM lab_settings_revision WHERE id=true) AS settings_revision,
                    w.worker_id=(SELECT worker_id FROM lab_cluster_role WHERE role_key='catalog') AS catalog_owner,
                    (SELECT count(*) FROM runs r WHERE r.worker_id=w.worker_id
                     AND (r.status IN ('CREATED','QUEUED') OR
                          (r.status='WAITING_PUBLISH' AND r.publish_status='PENDING'))) AS queued,
                    (SELECT count(*) FROM runs r WHERE r.worker_id=w.worker_id AND r.status='RUNNING') AS running
                FROM run_workers w ORDER BY worker_id
                """, staleMs);
    }

    public List<Map<String, Object>> projects() {
        if (!schemaReady()) return List.of();
        return jdbc.queryForList("SELECT id,name FROM projects ORDER BY name,id");
    }

    public URI address(String name) {
        if (!schemaReady()) return null;
        return jdbc.query("SELECT endpoint FROM run_workers WHERE worker_id=? AND ready",
                (rs, row) -> URI.create(rs.getString(1)), name).stream().findFirst().orElse(null);
    }

    ExternalGate externalGate(UUID executionId) {
        return jdbc.query("SELECT run_id, adapter_id FROM external_gate_execution WHERE id=?",
                (rs, row) -> new ExternalGate(rs.getObject("run_id", UUID.class), rs.getString("adapter_id")), executionId)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Внешний Gate не найден."));
    }

    record ExternalGate(UUID runId, String adapterId) {}

    boolean schemaReady() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass('run_workers') IS NOT NULL", Boolean.class));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RequestObservation request(LabRequestHistory.Entry entry) {
        if (!schemaReady()) return new RequestObservation(entry, null, null);
        Map<String, Object> run = entry.runId() != null
                ? first("SELECT id, worker_id, assignment_version, status FROM runs WHERE id=?", entry.runId())
                : entry.gateId() == null ? null : first("""
                        SELECT r.id, r.worker_id, r.assignment_version, r.status
                        FROM gate_instances g JOIN runs r ON r.id=g.run_id WHERE g.id=?
                        """, entry.gateId());
        String action = gateAction(entry.path());
        Map<String, Object> receipt = entry.result() != null && entry.result().status() == 202
                && entry.gateId() != null && entry.idempotencyKey() != null && action != null
                ? first("""
                        SELECT q.id, q.state, q.ingress_worker, q.accepted_at, q.applied_at,
                               (SELECT t.worker_id FROM run_worker_trace t
                                WHERE t.run_id=q.run_id AND t.event='run_gate_request.update'
                                  AND t.after_row->>'id'=q.id::text AND t.after_row->>'state'=q.state
                                ORDER BY t.seq DESC LIMIT 1) AS applied_by
                        FROM run_gate_request q WHERE q.gate_id=? AND q.request_key=? AND q.action=?
                        """, entry.gateId(), entry.idempotencyKey(), action)
                : null;
        return new RequestObservation(entry, run, receipt);
    }

    private Map<String, Object> first(String sql, Object... args) {
        return jdbc.queryForList(sql, args).stream().findFirst().orElse(null);
    }

    private static String gateAction(String path) {
        return switch (path.substring(path.lastIndexOf('/') + 1)) {
            case "answer" -> "ANSWER";
            case "submit-input" -> "INPUT";
            case "approve" -> "APPROVE";
            case "request-rework" -> "REWORK";
            default -> null;
        };
    }

    public record RequestObservation(LabRequestHistory.Entry request, Map<String, Object> run, Map<String, Object> receipt) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, ?> run(UUID id) {
        Map<String, JsonNode> tables = new LinkedHashMap<>();
        tables.put("runs", rows("SELECT * FROM runs WHERE id=?", id));
        tables.put("node_executions", rows("""
                SELECT n.* FROM node_executions n
                LEFT JOIN (
                    SELECT node_execution_id, min(sequence_no) AS started
                    FROM audit_events WHERE run_id=? AND event_type='node_execution_started'
                    GROUP BY node_execution_id
                ) sequence ON sequence.node_execution_id=n.id
                WHERE n.run_id=? ORDER BY sequence.started NULLS LAST,n.started_at,n.id
                """, id, id));
        tables.put("gate_instances", rows("SELECT * FROM gate_instances WHERE run_id=? ORDER BY opened_at,id", id));
        tables.put("artifact_versions", rows("SELECT * FROM artifact_versions WHERE run_id=? ORDER BY created_at,id", id));
        tables.put("run_repositories", rows("SELECT * FROM run_repositories WHERE run_id=? ORDER BY selection_order", id));
        tables.put("run_workers", rows("SELECT * FROM run_workers ORDER BY worker_id"));
        tables.put("run_gate_request", rows("""
                SELECT id, run_id, gate_id, request_key, actor_id, ingress_worker, action, expected_gate_version,
                    discussion_version, request_hash, state, accepted_at, applied_at
                FROM run_gate_request WHERE run_id=? ORDER BY accepted_at,id
                """, id));
        tables.put("run_input_blob", rows("""
                SELECT run_id, request_id, artifact_key, path, scope, sha256, expected_previous_sha, octet_length(content) AS size_bytes
                FROM run_input_blob WHERE run_id=? ORDER BY request_id,path
                """, id));
        tables.put("run_launch_input", rows("""
                SELECT i.run_id, f->>'name' AS name,
                    octet_length(decode(f->>'content_base64','base64')) AS size_bytes,
                    encode(sha256(decode(f->>'content_base64','base64')),'hex') AS sha256
                FROM run_launch_input i CROSS JOIN LATERAL jsonb_array_elements(i.files_json::jsonb) f
                WHERE i.run_id=?
                """, id));
        tables.put("run_effect", rows("SELECT * FROM run_effect WHERE run_id=? ORDER BY created_at,id", id));
        tables.put("external_gate_execution", rows("SELECT * FROM external_gate_execution WHERE run_id=? ORDER BY started_at,id", id));
        tables.put("external_gate_exchange", rows("""
                SELECT x.* FROM external_gate_exchange x JOIN external_gate_execution e ON e.id=x.execution_id
                WHERE e.run_id=? ORDER BY e.started_at,x.sequence_no
                """, id));
        tables.put("audit_events", rows("SELECT * FROM audit_events WHERE run_id=? ORDER BY sequence_no", id));
        return tables;
    }

    private JsonNode rows(String sql, Object... args) {
        String encoded = jdbc.queryForObject("SELECT coalesce(json_agg(t), '[]') FROM (" + sql + ") t", String.class, args);
        try {
            return json.readTree(encoded);
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Invalid PostgreSQL observation", malformed);
        }
    }
}
