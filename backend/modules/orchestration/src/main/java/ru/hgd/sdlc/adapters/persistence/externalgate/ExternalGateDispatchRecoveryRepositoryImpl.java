package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateDispatchRecoveryRepository;

import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class ExternalGateDispatchRecoveryRepositoryImpl implements ExternalGateDispatchRecoveryRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final RunChangeRecorder changes;

    public ExternalGateDispatchRecoveryRepositoryImpl(NamedParameterJdbcTemplate jdbc, RunChangeRecorder changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    @Override
    public List<InterruptedDispatch> findInterruptedDispatches(Identity worker, UUID afterExecutionId, int limit) {
        var parameters = new MapSqlParameterSource("workerId", worker.workerId())
                .addValue("incarnationId", worker.incarnationId())
                .addValue("afterExecutionId", afterExecutionId, Types.OTHER)
                .addValue("limit", limit);
        return jdbc.query("""
                SELECT e.id, e.run_id, e.node_id, e.node_execution_id, r.resource_version
                FROM external_gate_execution e
                JOIN runs r ON r.id = e.run_id
                JOIN run_workers w ON w.worker_id = r.worker_id
                WHERE w.worker_id = :workerId AND w.incarnation_id = :incarnationId AND w.state = 'STARTING'
                  AND r.status = 'WAITING_EXTERNAL_GATE' AND e.status = 'DISPATCHING'
                  AND e.node_id = r.current_node_id AND e.debug_continuation_epoch = r.debug_continuation_epoch
                  AND e.node_execution_id = (
                      SELECT n.id FROM node_executions n
                      WHERE n.run_id = r.id AND n.node_id = r.current_node_id
                      ORDER BY n.attempt_no DESC, n.id DESC LIMIT 1
                  )
                  AND (CAST(:afterExecutionId AS uuid) IS NULL OR e.id > :afterExecutionId)
                ORDER BY e.id LIMIT :limit
                """, parameters, (row, index) -> new InterruptedDispatch(row.getObject("id", UUID.class),
                new RunWork(row.getObject("run_id", UUID.class), worker.workerId(), worker.incarnationId(),
                        row.getLong("resource_version"), row.getString("node_id"),
                        row.getObject("node_execution_id", UUID.class))));
    }

    @Override
    public boolean markDeliveryUnknown(InterruptedDispatch interrupted) {
        var fence = interrupted.fence();
        // A callback or another transaction may already have settled this dispatch. Increment the
        // JPA version as well so an execution loaded before this update cannot overwrite it.
        boolean changed = jdbc.update("""
                UPDATE external_gate_execution e
                SET status = 'DELIVERY_UNKNOWN', error_code = 'DELIVERY_UNKNOWN', next_dispatch_at = NULL,
                    resource_version = e.resource_version + 1, updated_at = clock_timestamp()
                FROM runs r
                WHERE e.id = :executionId AND e.status = 'DISPATCHING'
                  AND e.run_id = r.id AND r.id = :runId AND e.node_execution_id = :attemptId
                  AND e.debug_continuation_epoch = r.debug_continuation_epoch
                """, Map.of("executionId", interrupted.executionId(), "runId", fence.runId(),
                "attemptId", fence.attemptId())) == 1;
        if (changed) {
            changes.record(fence.runId(), RunReadSection.EXTERNAL_GATE);
        }
        return changed;
    }
}
