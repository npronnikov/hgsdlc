package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.bootstrap.AuditStoreTestDatabase;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Заполнение обратного индекса ссылок (audit-008) на своей базе журнала: строки, записанные без
 * индекса, читаются партиями и получают те же ссылки, что дала бы запись; повтор и прерванное
 * заполнение добавляют только недостающее.
 */
class UserActivityRefsBackfillTest {

    /** Больше двух партий заполнения: граница партии проходит посреди журнала. */
    private static final int LEGACY_ROWS = AuditJournalDefaults.Refs.BACKFILL_BATCH * 2 + 500;

    private Journal journal;

    @AfterEach
    void close() {
        if (journal != null) {
            journal.jdbc().execute("SHUTDOWN");
        }
    }

    @Test
    void rowsWrittenWithoutTheIndexGetTheReferencesTheStoreWouldHaveWritten() throws Exception {
        journal = journal();
        insertLegacyRows(LEGACY_ROWS);
        // строка, записанная адаптером после появления индекса, ссылками уже обеспечена
        UserActivityEvent written = event(UUID.randomUUID(), "run-new", Map.of("schedule_id", "sch-7"));
        store().append(List.of(written));
        long before = countRefs();

        long inserted;
        try (Connection connection = journal.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            // как в изменении Liquibase: чтение и вставка идут по соединению транзакции
            inserted = UserActivityRefsBackfill.fill(sameConnection(connection), connection);
            // режим транзакции — прежний: заполнение не оставляет соединению autocommit
            assertThat(connection.getAutoCommit()).isFalse();
            connection.commit();
        }

        assertThat(inserted).isEqualTo(2L * LEGACY_ROWS);
        assertThat(countRefs()).isEqualTo(before + 2L * LEGACY_ROWS);
        assertThat(journal.jdbc().queryForObject("SELECT count(DISTINCT seq) FROM audit.user_activity_event_refs", Long.class))
                .isEqualTo(LEGACY_ROWS + 1L);
        assertThat(refsOf("run-0")).containsExactlyInAnyOrder("run:run-0", "schedule:sch-0");
        String last = "run-" + (LEGACY_ROWS - 1);
        assertThat(refsOf(last)).containsExactlyInAnyOrder("run:" + last, "schedule:sch-" + ((LEGACY_ROWS - 1) % 7));
        // ссылки строки адаптера не продублированы: их столько, сколько записал адаптер
        assertThat(refsOf("run-new")).containsExactlyInAnyOrder("run:run-new", "schedule:sch-7");
    }

    @Test
    void rerunAddsOnlyWhatIsMissingAndACompleteRerunAddsNothing() throws Exception {
        journal = journal();
        insertLegacyRows(LEGACY_ROWS);
        try (Connection connection = journal.dataSource().getConnection()) {
            assertThat(UserActivityRefsBackfill.fill(journal.jdbc(), connection)).isEqualTo(2L * LEGACY_ROWS);
        }
        long complete = countRefs();

        // заполнение прервано: у хвоста журнала ссылок нет
        int cut = LEGACY_ROWS / 2;
        journal.jdbc().update("DELETE FROM audit.user_activity_event_refs WHERE seq > (SELECT seq FROM audit.user_activity_events"
                + " WHERE entity_id = ?)", "run-" + cut);
        long lost = complete - countRefs();
        assertThat(lost).isEqualTo(2L * (LEGACY_ROWS - cut - 1));
        try (Connection connection = journal.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            assertThat(UserActivityRefsBackfill.fill(sameConnection(connection), connection)).isEqualTo(lost);
            connection.commit();
        }
        assertThat(countRefs()).isEqualTo(complete);

        // соединение без транзакции (autocommit) заполняется тем же образом; на месте всё — вставок нет
        try (Connection connection = journal.dataSource().getConnection()) {
            assertThat(connection.getAutoCommit()).isTrue();
            assertThat(UserActivityRefsBackfill.fill(journal.jdbc(), connection)).isZero();
        }
        assertThat(countRefs()).isEqualTo(complete);
    }

    @Test
    void emptyJournalLeavesNothingToDo() throws Exception {
        journal = journal();

        try (Connection connection = journal.dataSource().getConnection()) {
            assertThat(UserActivityRefsBackfill.fill(journal.jdbc(), connection)).isZero();
        }
        assertThat(countRefs()).isZero();
    }

    private static Journal journal() {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:refs-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        AuditStoreTestDatabase.migrateAudit(dataSource);
        return new Journal(dataSource, new JdbcTemplate(dataSource));
    }

    /** Шаблон запросов по одному соединению: его закрытие ничего не закрывает, коммит — дело вызывающего. */
    private static JdbcTemplate sameConnection(Connection connection) {
        return new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    private JdbcUserActivityStore store() {
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(journal.dataSource());
        return new JdbcUserActivityStore(journal.jdbc(), transactions);
    }

    /** Строки прежнего выпуска — прямо в таблицу, мимо адаптера: у них нет ссылок. */
    private void insertLegacyRows(int rows) {
        List<Object[]> batch = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            batch.add(new Object[]{UUID.randomUUID(), "run-" + i, "{\"schedule_id\":\"sch-" + (i % 7) + "\"}"});
        }
        journal.jdbc().batchUpdate("INSERT INTO audit.user_activity_events (id, occurred_at, user_id, username_snapshot, event_type,"
                + " action, entity_type, entity_id, result, details_json, schema_version)"
                + " VALUES (?, now(), 'system', 'system', 'USER_MUTATION', 'run.stage_changed', 'run', ?, 'SUCCESS', ?, 1)", batch);
    }

    private long countRefs() {
        return journal.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class);
    }

    private List<String> refsOf(String entityId) {
        return journal.jdbc().queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.entity_id = ?", String.class, entityId);
    }

    private static UserActivityEvent event(UUID id, String entityId, Map<String, Object> details) {
        return new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:15:30Z"), "alice", "Alice", "USER_MUTATION",
                "run.stage_changed", "run", entityId, null, null, "SUCCESS", null, null, null, null, null, null, null, null,
                false, 1, details, null, null, null, null);
    }

    private record Journal(DataSource dataSource, JdbcTemplate jdbc) {
    }
}
