package ru.hgd.sdlc.adapters.persistence.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class OwnedGateInputRepositoryImpl implements OwnedGateInputRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final RunChangeRecorder changes;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockAttempt(UUID runId, UUID attemptId) {
        return !jdbc.queryForList("""
                SELECT id FROM node_executions WHERE run_id = :runId AND id = :attemptId FOR UPDATE
                """, Map.of("runId", runId, "attemptId", attemptId), UUID.class).isEmpty();
    }

    @Override
    public Optional<UUID> pendingGateId(UUID runId) {
        return jdbc.query("SELECT pending_gate_id FROM runs WHERE id = :runId", Map.of("runId", runId),
                (row, index) -> Optional.ofNullable(row.getObject("pending_gate_id", UUID.class)))
                .stream().findFirst().orElse(Optional.empty());
    }

    @Override
    public List<AcceptedFile> findFiles(UUID runId, UUID gateId, UUID commandId) {
        return jdbc.query("""
                SELECT file_no, file_name, content FROM run_input_files
                WHERE run_id = :runId AND gate_id = :gateId AND source_id = :commandId ORDER BY file_no
                """, Map.of("runId", runId, "gateId", gateId, "commandId", commandId),
                (row, index) -> new AcceptedFile(row.getInt("file_no"), row.getString("file_name"),
                        row.getBytes("content")));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean clearPendingGate(UUID runId, UUID gateId) {
        boolean changed = jdbc.update("""
                UPDATE runs SET pending_gate_id = NULL WHERE id = :runId AND pending_gate_id = :gateId
                """, Map.of("runId", runId, "gateId", gateId)) == 1;
        if (changed) {
            changes.record(runId, RunChangeKind.GATE_CHANGED);
        }
        return changed;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markPendingGate(UUID runId, UUID gateId) {
        boolean changed = jdbc.update("""
                UPDATE runs SET pending_gate_id = :gateId WHERE id = :runId AND pending_gate_id IS NULL
                """, Map.of("runId", runId, "gateId", gateId)) == 1;
        if (changed) {
            changes.record(runId, RunChangeKind.GATE_CHANGED);
        }
        return changed;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean stage(UUID runId, UUID gateId, UUID commandId, List<AcceptedFile> files) {
        if (!markPendingGate(runId, gateId)) {
            return false;
        }
        var batch = files.stream().map(file -> new MapSqlParameterSource()
                .addValue("runId", runId).addValue("sourceId", commandId).addValue("fileNo", file.fileNo())
                .addValue("gateId", gateId).addValue("fileName", file.name()).addValue("content", file.content()))
                .toArray(MapSqlParameterSource[]::new);
        jdbc.batchUpdate("""
                INSERT INTO run_input_files(run_id, source_id, file_no, gate_id, file_name, content)
                VALUES (:runId, :sourceId, :fileNo, :gateId, :fileName, :content)
                """, batch);
        return true;
    }
}
