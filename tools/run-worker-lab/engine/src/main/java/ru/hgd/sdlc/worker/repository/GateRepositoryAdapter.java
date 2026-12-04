package ru.hgd.sdlc.worker.repository;

import java.util.List;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Kind;
import ru.hgd.sdlc.worker.domain.LabException;

@Repository
public class GateRepositoryAdapter implements GateRepositoryPort {
    private final JdbcTemplate jdbc;

    public GateRepositoryAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public Gate get(UUID id) { return read(id, false); }
    @Override
    public Gate lock(UUID id) { return read(id, true); }

    private Gate read(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM lab_runtime.gate_instances WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                GateRepositoryAdapter::map, id).stream().findFirst().orElseThrow(() -> LabException.missing("Gate not found"));
    }

    @Override
    public List<Gate> list(UUID runId) {
        return jdbc.query("""
                SELECT g.* FROM lab_runtime.gate_instances g
                LEFT JOIN lab_runtime.node_executions n ON n.id=g.execution_id
                WHERE g.run_id=? ORDER BY n.started_at,g.id
                """, GateRepositoryAdapter::map, runId);
    }

    static Gate map(ResultSet rs, int index) throws SQLException {
        String decision = rs.getString("decision");
        return new Gate(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getObject("execution_id", UUID.class), Kind.valueOf(rs.getString("kind")),
                rs.getLong("version"), rs.getString("status"), rs.getString("prompt"),
                decision == null ? null : Decision.valueOf(decision), rs.getLong("discussion_version"));
    }

    @Override
    public void open(UUID id, UUID run, UUID execution, Kind kind, String prompt) {
        jdbc.update("INSERT INTO lab_runtime.gate_instances(id,run_id,execution_id,kind,prompt) VALUES (?,?,?,?,?)",
                id, run, execution, kind.name(), prompt);
    }

    @Override
    public void storeInput(UUID id, byte[] bytes, String digest) {
        jdbc.update("INSERT INTO lab_runtime.run_input_blob(gate_id,bytes,digest) VALUES (?,?,?)", id, bytes, digest);
    }

    @Override
    public void accept(UUID id, Decision decision) {
        jdbc.update("""
                UPDATE lab_runtime.gate_instances SET version=version+1,status='ACCEPTED',decision=?
                WHERE id=?
                """, decision.name(), id);
    }

    @Override
    public void recordArtifact(UUID id, String path, String digest) {
        jdbc.update("INSERT INTO lab_runtime.artifact_versions(gate_id,path,digest) VALUES (?,?,?)", id, path, digest);
    }

    @Override
    public void markApplied(UUID id) {
        jdbc.update("UPDATE lab_runtime.gate_instances SET status='APPLIED' WHERE id=?", id);
    }

    @Override
    public void close(UUID id, String status) {
        jdbc.update("UPDATE lab_runtime.gate_instances SET status=?,version=version+1 WHERE id=?", status, id);
    }

    @Override
    public long messageCount(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM lab_runtime.gate_messages WHERE gate_id=?", Long.class, id);
    }

    @Override
    public void addMessage(UUID gate, UUID id, String actor, String body) {
        jdbc.update("INSERT INTO lab_runtime.gate_messages(id,gate_id,actor,body) VALUES (?,?,?,?)", id, gate, actor, body);
        jdbc.update("UPDATE lab_runtime.gate_instances SET discussion_version=discussion_version+1 WHERE id=?", gate);
    }


    @Override
    public Input input(UUID gateId) {
        return jdbc.queryForObject("SELECT bytes,digest FROM lab_runtime.run_input_blob WHERE gate_id=?",
                (rs, n) -> new Input(rs.getBytes(1), rs.getString(2)), gateId);
    }

    @Override
    public List<Message> messages(UUID gateId) {
        return jdbc.query("SELECT id,actor,body FROM lab_runtime.gate_messages WHERE gate_id=? ORDER BY created_at,id",
                (rs, n) -> new Message(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), gateId);
    }
}
