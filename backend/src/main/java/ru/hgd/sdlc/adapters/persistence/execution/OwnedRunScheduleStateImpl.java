package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "hgsdlc.worker.schema-v2.enabled", havingValue = "true")
public class OwnedRunScheduleStateImpl implements OwnedRunScheduleState {
    private final NamedParameterJdbcTemplate jdbc;

    public OwnedRunScheduleStateImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Map.of(), OffsetDateTime.class).toInstant();
    }

    @Override
    public List<UUID> dueIds(Instant now, UUID cursor, int limit) {
        return jdbc.queryForList("""
                SELECT id FROM run_schedules
                WHERE status = 'ACTIVE' AND (next_fire_at <= (:now AT TIME ZONE 'UTC') OR pending_fire_at IS NOT NULL)
                    AND (:cursor IS NULL OR id > :cursor)
                ORDER BY id LIMIT :limit
                """, new MapSqlParameterSource()
                .addValue("now", now.atOffset(ZoneOffset.UTC))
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
