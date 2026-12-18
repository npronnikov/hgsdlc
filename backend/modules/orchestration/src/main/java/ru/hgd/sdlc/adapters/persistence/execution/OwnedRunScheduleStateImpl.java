package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedRunScheduleStateImpl implements OwnedRunScheduleState {
    private final NamedParameterJdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;

    public OwnedRunScheduleStateImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
        dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
    }

    @Override
    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Map.of(), OffsetDateTime.class).toInstant();
    }

    @Override
    public List<UUID> dueIds(Instant now, UUID cursor, int limit) {
        var utc = now.atOffset(ZoneOffset.UTC);
        boolean h2 = dialect == RuntimePersistenceDialect.H2;
        // H2's JPA Instant mapping stores TIMESTAMP in the session timezone; PostgreSQL stores UTC here.
        String cutoff = h2 ? "CAST(:now AS TIMESTAMP)" : "(:now AT TIME ZONE 'UTC')";
        return jdbc.queryForList("""
                SELECT id FROM run_schedules
                WHERE status = 'ACTIVE' AND (next_fire_at <= %s OR pending_fire_at IS NOT NULL)
                    AND (:cursor IS NULL OR id > :cursor)
                ORDER BY id LIMIT :limit
                """.formatted(cutoff), new MapSqlParameterSource()
                .addValue("now", utc, Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("cursor", cursor, Types.OTHER, "uuid")
                .addValue("limit", limit), UUID.class);
    }

    @Override
    public Instant pendingFire(UUID scheduleId) {
        var fires = jdbc.query("""
                SELECT pending_fire_at FROM run_schedules WHERE id = :id
                """, Map.of("id", scheduleId), (row, index) -> row.getObject(1, OffsetDateTime.class));
        return fires.isEmpty() || fires.getFirst() == null ? null : fires.getFirst().toInstant();
    }

    @Override
    public void setPendingFire(UUID scheduleId, Instant fireAt) {
        jdbc.update("UPDATE run_schedules SET pending_fire_at = :fireAt WHERE id = :id",
                new MapSqlParameterSource("id", scheduleId).addValue("fireAt",
                        fireAt == null ? null : fireAt.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE));
    }
}
