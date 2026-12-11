package ru.hgd.sdlc.useractivity;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Журнал действий на настоящем Postgres: таблица создаётся всей цепочкой миграций,
 * курсор seq наполняется из sequence и остаётся уникальным.
 */
@Testcontainers(disabledWithoutDocker = true)
class UserActivityMigrationPostgresTest {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void migrationCreatesAppendOnlyJournalWithSequenceBackedCursor() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, db).update(new Contexts());
        }

        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        insertEvent(jdbc, first, "alice", "LOGIN");
        insertEvent(jdbc, second, "bob", "USER_MUTATION");

        List<Long> sequences = jdbc.queryForList("SELECT seq FROM user_activity_events ORDER BY seq", Long.class);
        assertThat(sequences).hasSize(2).isSorted();
        assertThat(sequences.get(1)).isGreaterThan(sequences.get(0));

        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE tablename = 'user_activity_events'", String.class);
        assertThat(indexes).contains("ux_uae_seq", "idx_uae_time", "idx_uae_user_time", "idx_uae_type_time", "idx_uae_entity");

        assertThat(jdbc.queryForObject(
                "SELECT ip FROM user_activity_events WHERE id = ?", String.class, first)).isEqualTo("203.0.113.42");
        assertThat(jdbc.queryForObject(
                "SELECT is_scheduled FROM user_activity_events WHERE id = ?", Boolean.class, first)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT details_json FROM user_activity_events WHERE id = ?", String.class, first)).isEqualTo("{\"session\":\"s-1\"}");
    }

    @Test
    void cursorSequenceColumnRejectsDuplicates() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, db).update(new Contexts());
        }
        long rowsBefore = jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class);
        UUID taken = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                VALUES (?, 7, now(), 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS')
                """, taken);
        assertThat(jdbc.queryForObject("SELECT seq FROM user_activity_events WHERE id = ?", Long.class, taken)).isEqualTo(7L);

        // второй запуск того же сценария/восстановление из бэкапа не должно молча создавать второй курсор «7»
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                VALUES (?, 7, now(), 'bob', 'Bob', 'LOGIN', 'auth.login', 'SUCCESS')
                """, UUID.randomUUID()))
                .isInstanceOf(DuplicateKeyException.class);
        // оба теста делят один контейнер: сравниваем с числом строк до неудачной вставки
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class)).isEqualTo(rowsBefore + 1);
    }

    /** Адаптер записи в базу — тот же, что работает на площадке и в отдельном сервисе аудита. */
    @Test
    void databaseStoreWritesContractEventsAndIgnoresRedelivery() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, db).update(new Contexts());
        }
        JdbcUserActivityStore store = new JdbcUserActivityStore(jdbc, new DataSourceTransactionManager(dataSource));
        UUID redelivered = UUID.randomUUID();
        Instant occurred = Instant.parse("2026-12-07T10:15:30.123Z");
        long rowsBefore = jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class);

        store.append(List.of(contractEvent(redelivered, "alice", occurred)));
        // повторная доставка того же сообщения — в одном батче с новыми событиями
        store.append(List.of(contractEvent(redelivered, "alice", occurred),
                contractEvent(UUID.randomUUID(), "bob", occurred), contractEvent(UUID.randomUUID(), "carol", occurred)));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class)).isEqualTo(rowsBefore + 3);
        assertThat(jdbc.queryForObject("SELECT user_id FROM user_activity_events WHERE id = ?", String.class, redelivered))
                .isEqualTo("alice");
        assertThat(jdbc.queryForObject("SELECT ip FROM user_activity_events WHERE id = ?", String.class, redelivered))
                .isEqualTo("203.0.113.42");
        assertThat(jdbc.queryForObject("SELECT details_json FROM user_activity_events WHERE id = ?", String.class, redelivered))
                .isEqualTo("{\"session\":\"s-1\"}");
        assertThat(jdbc.queryForObject("SELECT occurred_at FROM user_activity_events WHERE id = ?", OffsetDateTime.class, redelivered)
                .toInstant()).isEqualTo(occurred);
        assertThat(jdbc.queryForObject("SELECT seq FROM user_activity_events WHERE id = ?", Long.class, redelivered)).isPositive();
    }

    private static UserActivityEvent contractEvent(UUID id, String userId, Instant occurred) {
        return new UserActivityEvent(null, id, occurred, userId, userId, "LOGIN", "auth.login", "auth_session", "s-1",
                null, null, "SUCCESS", null, "203.0.113.42", null, "POST", "/api/auth/login", "req-1", 200, null,
                false, 1, Map.of("session", "s-1"), null, null, null, null);
    }

    private static void insertEvent(JdbcTemplate jdbc, UUID id, String userId, String eventType) {
        jdbc.update("""
                INSERT INTO user_activity_events(id, occurred_at, user_id, username_snapshot, event_type, action, result, ip, details_json)
                VALUES (?, now(), ?, ?, ?, 'auth.login', 'SUCCESS', '203.0.113.42', '{"session":"s-1"}')
                """, id, userId, userId.toUpperCase(), eventType);
    }
}
