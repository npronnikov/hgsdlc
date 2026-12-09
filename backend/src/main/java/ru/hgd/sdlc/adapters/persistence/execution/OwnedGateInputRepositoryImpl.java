package ru.hgd.sdlc.adapters.persistence.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class OwnedGateInputRepositoryImpl implements OwnedGateInputRepository {
    private final NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockAttempt(UUID runId, UUID attemptId) {
        return !jdbc.queryForList("""
                SELECT id FROM node_executions WHERE run_id = :runId AND id = :attemptId FOR UPDATE
                """, Map.of("runId", runId, "attemptId", attemptId), UUID.class).isEmpty();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean stage(UUID runId, UUID gateId, UUID commandId, List<AcceptedFile> files) {
        int changed = jdbc.update("""
                UPDATE runs SET pending_gate_id = :gateId WHERE id = :runId AND pending_gate_id IS NULL
                """, Map.of("runId", runId, "gateId", gateId));
        if (changed != 1) {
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
