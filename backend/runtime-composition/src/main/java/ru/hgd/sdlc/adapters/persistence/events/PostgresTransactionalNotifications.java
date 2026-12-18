package ru.hgd.sdlc.adapters.persistence.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Uses the business transaction's JDBC connection; PostgreSQL delivers notifications at commit. */
public final class PostgresTransactionalNotifications {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public PostgresTransactionalNotifications(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void publish(String channel, Object event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Event publication requires the writer transaction");
        }
        try {
            jdbc.query("SELECT pg_notify(?, ?)", rs -> { }, channel, mapper.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize change event", e);
        }
    }
}
