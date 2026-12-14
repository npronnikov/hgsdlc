package ru.hgd.sdlc.adapters.persistence.externalgate;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGatePurgeRepository;

import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class ExternalGatePurgeRepositoryImpl implements ExternalGatePurgeRepository {
    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public void purgeByRunIds(List<UUID> runIds) {
        if (runIds.isEmpty()) {
            return;
        }
        var params = new MapSqlParameterSource("runIds", runIds);
        jdbc.update("DELETE FROM external_gate_callback WHERE run_id IN (:runIds)", params);
        jdbc.update("DELETE FROM external_gate_exchange WHERE execution_id IN "
                + "(SELECT id FROM external_gate_execution WHERE run_id IN (:runIds))", params);
        jdbc.update("DELETE FROM external_gate_execution WHERE run_id IN (:runIds)", params);
        jdbc.update("DELETE FROM run_external_gate_binding WHERE run_id IN (:runIds)", params);
    }

    @Override
    public void finalizeDeletedAdapters() {
        jdbc.getJdbcTemplate().update("DELETE FROM external_adapter_config a WHERE a.deleted_at IS NOT NULL "
                + "AND a.secret_deleted_at IS NOT NULL AND NOT EXISTS "
                + "(SELECT 1 FROM run_external_gate_binding b WHERE b.adapter_id = a.id)");
    }
}
