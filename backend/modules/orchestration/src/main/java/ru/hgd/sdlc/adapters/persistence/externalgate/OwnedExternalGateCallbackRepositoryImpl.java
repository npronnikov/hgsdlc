package ru.hgd.sdlc.adapters.persistence.externalgate;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedExternalGateCallbackRepositoryImpl implements OwnedExternalGateCallbackRepository {
    private final JdbcTemplate jdbc;
    private final RunChangeRecorder changes;

    @Override
    public Instant databaseNow() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
    }

    @Override
    public Optional<UUID> findRunId(UUID executionId) {
        return jdbc.queryForList("SELECT run_id FROM external_gate_execution WHERE id=?", UUID.class, executionId)
                .stream().findFirst();
    }

    @Override
    public Optional<String> findResult(UUID executionId) {
        return jdbc.queryForList("""
                SELECT callback_result_json FROM external_gate_execution
                WHERE id=? AND callback_result_json IS NOT NULL
                """, String.class, executionId).stream().findFirst();
    }

    @Override
    public boolean saveFirstResult(UUID executionId, UUID exchangeId, String resultJson) {
        boolean changed = jdbc.update("""
                UPDATE external_gate_execution SET terminal_exchange_id = ?, callback_result_json = ?,
                    resource_version = resource_version + 1, updated_at = clock_timestamp()
                WHERE id = ? AND callback_result_json IS NULL
                """, exchangeId, resultJson, executionId) == 1;
        if (changed) {
            changes.record(findRunId(executionId).orElseThrow(), RunChangeKind.GATE_CHANGED);
        }
        return changed;
    }
}
