package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityQuarantinePort;

import java.time.OffsetDateTime;

/**
 * Карантин в базе журнала: {@code audit.user_activity_quarantine}; роль приложения имеет на неё только INSERT и SELECT.
 * Тело отвергнутой записи хранится байтами — как оно пришло в топик.
 */
public final class JdbcUserActivityQuarantine implements UserActivityQuarantinePort {

    static final String INSERT_SQL = """
            INSERT INTO audit.user_activity_quarantine (topic, "partition", "offset", reason, received_at, payload)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """;

    private final JdbcTemplate jdbc;

    public JdbcUserActivityQuarantine(AuditStore auditStore) {
        this.jdbc = auditStore.jdbc();
    }

    @Override
    public void quarantine(Rejected record) {
        jdbc.update(INSERT_SQL, record.topic(), record.partition(), record.offset(), record.reason(),
                OffsetDateTime.now(), record.payload());
    }
}
