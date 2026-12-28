package ru.hgd.sdlc.useractivity;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityRepository;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.AuditStoreTestDatabase;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Журнал действий на настоящем Postgres: таблица создаётся всей цепочкой миграций,
 * курсор seq наполняется из sequence и остаётся уникальным.
 */
@Testcontainers(disabledWithoutDocker = true)
class UserActivityMigrationPostgresTest {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String JOB_LEASE_CHANGELOG = "db/changelog/audit/004-user-activity-job-lease.sql";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void migrationCreatesAppendOnlyJournalWithSequenceBackedCursor() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        migrate(dataSource);

        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        insertEvent(jdbc, first, "alice", "LOGIN");
        insertEvent(jdbc, second, "bob", "USER_MUTATION");

        List<Long> sequences = jdbc.queryForList("SELECT seq FROM audit.user_activity_events ORDER BY seq", Long.class);
        assertThat(sequences).hasSize(2).isSorted();
        assertThat(sequences.get(1)).isGreaterThan(sequences.get(0));

        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'audit' AND tablename = 'user_activity_events'", String.class);
        assertThat(indexes).contains("ux_uae_seq", "idx_uae_time", "idx_uae_user_time", "idx_uae_type_time", "idx_uae_entity",
                "idx_uae_stored");

        assertThat(jdbc.queryForObject(
                "SELECT ip FROM audit.user_activity_events WHERE id = ?", String.class, first)).isEqualTo("203.0.113.42");
        assertThat(jdbc.queryForObject(
                "SELECT is_scheduled FROM audit.user_activity_events WHERE id = ?", Boolean.class, first)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT details_json FROM audit.user_activity_events WHERE id = ?", String.class, first).replace(" ", ""))
                // jsonb хранит детали в своём виде — с пробелом после двоеточия
                .isEqualTo("{\"session\":\"s-1\"}");
    }

    @Test
    void cursorSequenceColumnRejectsDuplicates() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        migrate(dataSource);
        long rowsBefore = jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);
        // тесты класса делят один контейнер и расходуют последовательность: курсор берётся заведомо свободный
        long cursor = jdbc.queryForObject("SELECT coalesce(max(seq), 0) FROM audit.user_activity_events", Long.class) + 1_000;
        UUID taken = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO audit.user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                VALUES (?, ?, now(), 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS')
                """, taken, cursor);
        assertThat(jdbc.queryForObject("SELECT seq FROM audit.user_activity_events WHERE id = ?", Long.class, taken)).isEqualTo(cursor);

        // второй запуск того же сценария/восстановление из бэкапа не должно молча создавать второй курсор с тем же номером
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO audit.user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                VALUES (?, ?, now(), 'bob', 'Bob', 'LOGIN', 'auth.login', 'SUCCESS')
                """, UUID.randomUUID(), cursor))
                .isInstanceOf(DuplicateKeyException.class);
        // сравниваем с числом строк до неудачной вставки
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(rowsBefore + 1);
        // строка с явно заданным номером не остаётся в общей базе: следующие тесты берут номера из последовательности
        jdbc.update("DELETE FROM audit.user_activity_events WHERE id = ?", taken);
    }

    /** Адаптер записи в базу — тот же, что работает на площадке и в отдельном сервисе аудита. */
    @Test
    void databaseStoreWritesContractEventsAndIgnoresRedelivery() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        migrate(dataSource);
        JdbcUserActivityStore store = JournalStores.of(dataSource).store();
        UUID redelivered = UUID.randomUUID();
        Instant occurred = Instant.parse("2026-12-07T10:15:30.123Z");
        long rowsBefore = jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);

        store.append(List.of(contractEvent(redelivered, "alice", occurred)));
        // повторная доставка того же сообщения — в одном батче с новыми событиями
        store.append(List.of(contractEvent(redelivered, "alice", occurred),
                contractEvent(UUID.randomUUID(), "bob", occurred), contractEvent(UUID.randomUUID(), "carol", occurred)));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(rowsBefore + 3);
        assertThat(jdbc.queryForObject("SELECT user_id FROM audit.user_activity_events WHERE id = ?", String.class, redelivered))
                .isEqualTo("alice");
        assertThat(jdbc.queryForObject("SELECT ip FROM audit.user_activity_events WHERE id = ?", String.class, redelivered))
                .isEqualTo("203.0.113.42");
        assertThat(jdbc.queryForObject("SELECT details_json FROM audit.user_activity_events WHERE id = ?", String.class, redelivered)
                .replace(" ", "")).isEqualTo("{\"session\":\"s-1\"}");
        assertThat(jdbc.queryForObject("SELECT occurred_at FROM audit.user_activity_events WHERE id = ?", OffsetDateTime.class, redelivered)
                .toInstant()).isEqualTo(occurred);
        assertThat(jdbc.queryForObject("SELECT seq FROM audit.user_activity_events WHERE id = ?", Long.class, redelivered)).isPositive();
    }

    /** Параллельные писатели без блокировок: одно и то же событие лежит одной строкой, ссылки — без повторов. */
    @Test
    void concurrentWritersStoreEachEventOnce() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            AuditStoreTestDatabase.migrateAudit(audit);
            JdbcTemplate jdbc = new JdbcTemplate(audit);
            List<UserActivityEvent> shared = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                shared.add(contractEvent(UUID.randomUUID(), "shared-" + i, Instant.parse("2026-12-07T10:15:30Z"),
                        Map.of("run_id", "run-" + i)));
            }
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Future<?>> writers = new ArrayList<>();
                for (int thread = 0; thread < 6; thread++) {
                    List<UserActivityEvent> batch = new ArrayList<>(shared);
                    batch.add(contractEvent(UUID.randomUUID(), "writer-" + thread, Instant.now()));
                    writers.add(pool.submit(() -> JournalStores.of(audit).store().append(batch)));
                }
                for (Future<?> writer : writers) {
                    writer.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(18L);
            assertThat(jdbc.queryForObject("SELECT count(DISTINCT id) FROM audit.user_activity_events", Long.class)).isEqualTo(18L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class))
                    .isEqualTo(12 * 2 + 6);
            assertThat(jdbc.queryForList("SELECT count(*) FROM audit.user_activity_event_refs r"
                    + " WHERE NOT EXISTS (SELECT 1 FROM audit.user_activity_events e WHERE e.seq = r.seq)", Long.class))
                    .containsExactly(0L);
        } finally {
            dropDatabase(databaseName);
        }
    }

    /**
     * Обновление базы, в которой журнал уже ведётся: строки, записанные до появления колонки, получают
     * текущую версию схемы, их содержимое не переписывается.
     */
    @Test
    void upgradeVersionsExistingRows() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        migrate(dataSource);
        // база, последний раз мигрировавшая до аренды и версии схемы: их объекты убраны, как будто их не было
        jdbc.execute("ALTER TABLE audit.user_activity_events DROP COLUMN schema_version");
        jdbc.execute("DROP TABLE audit.user_activity_job_lease");
        // история журнала — своя таблица: из неё и стирается запись об изменении
        jdbc.update("DELETE FROM audit_databasechangelog WHERE filename = ?", JOB_LEASE_CHANGELOG);
        UUID oldRow = UUID.randomUUID();
        insertEvent(jdbc, oldRow, "oscar", "LOGIN");
        assertThat(columns(jdbc)).doesNotContain("schema_version");
        assertThatThrownBy(() -> JournalStores.of(dataSource).store()
                .append(List.of(contractEvent(UUID.randomUUID(), "alice", Instant.now()))))
                .isInstanceOf(RuntimeException.class);

        migrateAudit(dataSource, JOB_LEASE_CHANGELOG);
        // повторное применение ничего не меняет: изменение уже отмечено
        migrateAudit(dataSource, JOB_LEASE_CHANGELOG);

        assertThat(columns(jdbc)).contains("schema_version");
        assertThat(jdbc.queryForList("SELECT DISTINCT schema_version FROM audit.user_activity_events", Integer.class))
                .containsExactly(1);
        assertThat(jdbc.queryForObject("SELECT user_id FROM audit.user_activity_events WHERE id = ?", String.class, oldRow))
                .isEqualTo("oscar");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_databasechangelog WHERE filename = ?", Integer.class,
                JOB_LEASE_CHANGELOG)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT job FROM audit.user_activity_job_lease", String.class)).containsExactly("cleanup");
        // тесты класса делят один контейнер, а следующий берёт номер последовательности по счёту строк:
        // старая строка убирается, номер возвращается туда, где был до неё
        jdbc.update("DELETE FROM audit.user_activity_events WHERE id = ?", oldRow);
        jdbc.queryForObject("SELECT setval('audit.user_activity_event_seq', (SELECT max(seq) FROM audit.user_activity_events))",
                Long.class);
    }

    /**
     * PostgreSQL не хранит нулевой знак в тексте: раньше один такой знак в любом поле отвергал
     * батч целиком, и тот вставал в очередь повтора навсегда.
     */
    @Test
    void nullCharacterIsDroppedBeforePostgresSeesTheEvent() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            AuditStoreTestDatabase.migrateAudit(audit);
            var jdbc = new JdbcTemplate(audit);
            UUID id = UUID.randomUUID();
            UserActivityEvent event = new UserActivityEvent(1, id, Instant.now(), "alice", "Al\u0000ice", "LOGIN",
                    "auth.login", "auth_session", "s\u0000-1", "Boss\u0000", null, "SUCCESS", "E\u00001", "203.0.113.42",
                    "curl\u0000/8", "POST", "/lo\u0000gin", "r\u00001", 200, null, false, 1, Map.of("note", "a\u0000b"),
                    "ses\u0000", null, "no\u0000de", "failed\u0000here");

            JournalStores.of(audit).store().append(List.of(event));

            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT username_snapshot, entity_title_snapshot, error_code, user_agent, http_path, details_json, "
                            + "source_node, error_message FROM audit.user_activity_events WHERE id = ?", id);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).values()).allSatisfy(value -> assertThat(String.valueOf(value)).doesNotContain("\u0000"));
            assertThat(rows.get(0)).containsEntry("username_snapshot", "Alice").containsEntry("entity_title_snapshot", "Boss")
                    .containsEntry("error_message", "failedhere");
            // jsonb хранит детали в своём виде и не принимает escape нулевого знака: адаптер его убирает
            assertThat(String.valueOf(rows.get(0).get("details_json"))).isEqualTo("{\"note\": \"ab\"}");
        } finally {
            dropDatabase(databaseName);
        }
    }

    /**
     * Конфликт не по идентификатору (номер последовательности занят строкой, вставленной вне
     * адаптера) не проходит бесследно: батч отвергается целиком.
     */
    @Test
    void conflictOnAnotherConstraintRejectsTheBatchInsteadOfSkippingTheRow() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            AuditStoreTestDatabase.migrateAudit(audit);
            var fresh = JournalStores.of(audit);
            JdbcTemplate jdbc = fresh.jdbc();
            // следующий номер последовательности — тот, что возьмёт адаптер, — занят строкой вне адаптера
            long taken = jdbc.queryForObject("SELECT nextval('audit.user_activity_event_seq')", Long.class) + 1;
            UUID foreign = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO audit.user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                    VALUES (?, ?, now(), 'oscar', 'Oscar', 'LOGIN', 'auth.login', 'SUCCESS')
                    """, foreign, taken);
            long rowsBefore = jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);

            assertThatThrownBy(() -> fresh.store().append(List.of(contractEvent(UUID.randomUUID(), "alice", Instant.now()))))
                    .isInstanceOf(IllegalStateException.class);
            // ничего не вставлено
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(rowsBefore);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class)).isZero();
        } finally {
            dropDatabase(databaseName);
        }
    }

    /**
     * Отдельная физическая база журнала (USER_AUDIT_DB_URL): на ней работает только changelog журнала.
     * Ни одной таблицы платформы в ней нет, журнал пишется и читается через своё подключение,
     * а повторный запуск changelog ничего не меняет.
     */
    @Test
    void journalLivesInItsOwnDatabaseWhenItIsConfigured() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            AuditStoreTestDatabase.migrateAudit(audit);
            var jdbc = new JdbcTemplate(audit);
            assertThat(jdbc.queryForList("SELECT schemaname || '.' || tablename FROM pg_tables"
                    + " WHERE schemaname NOT IN ('pg_catalog', 'information_schema')", String.class))
                    .containsExactlyInAnyOrder("audit.user_activity_events", "audit.user_activity_job_lease",
                            "audit.user_activity_event_refs", "audit.user_activity_quarantine",
                            "public.audit_databasechangelog", "public.audit_databasechangelog_lock");

            JournalStores.Fresh store = JournalStores.of(audit);
            store.store().append(List.of(contractEvent(UUID.randomUUID(), "alice", Instant.parse("2026-12-07T10:15:30Z"))));

            AuditStoreTestDatabase.migrateAudit(audit);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(1);
            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog ORDER BY orderexecuted",
                    String.class)).containsExactly("audit-001-schema:EXECUTED", "audit-002-events:EXECUTED",
                    "audit-003-event-contract:EXECUTED", "audit-004-job-lease:EXECUTED",
                    "audit-006-move-postgresql:MARK_RAN",
                    "audit-007-seq-unique-constraint-postgresql:EXECUTED", "audit-007-event-refs:EXECUTED",
                    "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:EXECUTED",
                            "audit-010-quarantine-payload-bytes-postgresql:EXECUTED");
        } finally {
            dropDatabase(databaseName);
        }
    }

    /**
     * База, где журнал вёл прежний выпуск в основной схеме: changelog журнала переносит таблицы,
     * индексы, последовательность и строки в схему audit одной командой, не повторяя создание.
     */
    @Test
    void legacyLayoutInThePublicSchemaIsMovedIntoTheAuditSchema() throws Exception {
        String databaseName = newDatabase();
        DataSource legacy = database(databaseName);
        try {
            JournalStores.migrateLegacyLayout(legacy);
            var jdbc = new JdbcTemplate(legacy);
            UUID oldRow = UUID.randomUUID();
            insertLegacyRow(jdbc, oldRow, "oscar");
            assertThat(jdbc.queryForList("SELECT schemaname FROM pg_tables WHERE tablename = 'user_activity_events'", String.class))
                    .containsExactly("public");

            AuditStoreTestDatabase.migrateAudit(legacy);

            assertThat(jdbc.queryForList("SELECT schemaname FROM pg_tables WHERE tablename = 'user_activity_events'", String.class))
                    .containsExactly("audit");
            assertThat(jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname = 'public' AND tablename LIKE 'user_activity%'"))
                    .isEmpty();
            assertThat(jdbc.queryForObject("SELECT user_id FROM audit.user_activity_events WHERE id = ?", String.class, oldRow))
                    .isEqualTo("oscar");
            // умолчание колонки указывает на последовательность в её схеме: строка без номера получает следующий номер
            insertRow(jdbc, "audit.user_activity_events", UUID.randomUUID(), "alice");
            assertThat(jdbc.queryForList("SELECT user_id FROM audit.user_activity_events ORDER BY seq", String.class))
                    .containsExactly("oscar", "alice");
            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog ORDER BY orderexecuted",
                    String.class)).containsExactly("audit-001-schema:EXECUTED", "audit-002-events:MARK_RAN",
                    "audit-003-event-contract:MARK_RAN", "audit-004-job-lease:MARK_RAN",
                    "audit-006-move-postgresql:EXECUTED",
                    "audit-007-seq-unique-constraint-postgresql:EXECUTED", "audit-007-event-refs:EXECUTED",
                    "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:EXECUTED",
                            "audit-010-quarantine-payload-bytes-postgresql:EXECUTED");
        } finally {
            dropDatabase(databaseName);
        }
    }

    /** База, где журнал уже перенесён, а история этого подключения пуста: ни создание, ни перенос не повторяются. */
    @Test
    void journalAlreadyInTheAuditSchemaIsLeftAsItIs() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            JournalStores.migrateLegacyLayout(audit);
            var jdbc = new JdbcTemplate(audit);
            UUID row = UUID.randomUUID();
            insertLegacyRow(jdbc, row, "oscar");
            // схему создаёт changelog журнала (audit-001): здесь она есть, как на базе после переноса
            jdbc.execute("CREATE SCHEMA audit");
            for (String object : List.of("user_activity_events", "user_activity_job_lease")) {
                jdbc.execute("ALTER TABLE " + object + " SET SCHEMA audit");
            }
            jdbc.execute("ALTER SEQUENCE user_activity_event_seq SET SCHEMA audit");

            AuditStoreTestDatabase.migrateAudit(audit);

            assertThat(jdbc.queryForObject("SELECT user_id FROM audit.user_activity_events WHERE id = ?", String.class, row))
                    .isEqualTo("oscar");
            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog ORDER BY orderexecuted",
                    String.class)).containsExactly("audit-001-schema:EXECUTED", "audit-002-events:MARK_RAN",
                    "audit-003-event-contract:MARK_RAN", "audit-004-job-lease:MARK_RAN",
                    "audit-006-move-postgresql:MARK_RAN",
                    "audit-007-seq-unique-constraint-postgresql:EXECUTED", "audit-007-event-refs:EXECUTED",
                    "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:EXECUTED",
                            "audit-010-quarantine-payload-bytes-postgresql:EXECUTED");
        } finally {
            dropDatabase(databaseName);
        }
    }

    /**
     * Карантин прежнего выпуска: тело текстом. Миграция переводит колонку в байты, не потеряв записанные
     * тела, — и после неё карантин принимает тело с нулевым знаком, которого PostgreSQL в тексте не хранит.
     */
    @Test
    void quarantineBodyBecomesBytesAndKeepsTheRowsWrittenBefore() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            var jdbc = new JdbcTemplate(audit);
            jdbc.execute("CREATE SCHEMA audit");
            jdbc.execute("""
                    CREATE TABLE audit.user_activity_quarantine (
                        id          BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                        topic       VARCHAR(255)             NOT NULL,
                        "partition" INT                      NOT NULL,
                        "offset"    BIGINT                   NOT NULL,
                        reason      VARCHAR(64)              NOT NULL,
                        received_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        payload     TEXT,
                        UNIQUE (topic, "partition", "offset"))
                    """);
            String body = "{\"user_id\":\"alice\",\"note\":\"проверка\"}";
            jdbc.update("INSERT INTO audit.user_activity_quarantine"
                    + " (topic, \"partition\", \"offset\", reason, received_at, payload)"
                    + " VALUES ('user-activity-events', 0, 7, 'user_activity_event_malformed', now(), ?)", body);

            AuditStoreTestDatabase.migrateAudit(audit);

            assertThat(jdbc.queryForObject("SELECT data_type FROM information_schema.columns"
                    + " WHERE table_schema = 'audit' AND table_name = 'user_activity_quarantine' AND column_name = 'payload'",
                    String.class)).isEqualTo("bytea");
            // тело, записанное текстом, читается теми же знаками
            assertThat(jdbc.queryForObject("SELECT CONVERT_FROM(payload, 'UTF8') FROM audit.user_activity_quarantine"
                    + " WHERE \"offset\" = 7", String.class)).isEqualTo(body);
            jdbc.update("INSERT INTO audit.user_activity_quarantine"
                    + " (topic, \"partition\", \"offset\", reason, received_at, payload)"
                    + " VALUES ('user-activity-events', 0, 8, 'RejectedBatchException SQLState 22021', now(), ?)",
                    new byte[]{0x7b, 0x00, 0x61, 0x7b});
            assertThat(jdbc.queryForObject("SELECT encode(payload, 'hex') FROM audit.user_activity_quarantine"
                    + " WHERE \"offset\" = 8", String.class)).isEqualTo("7b00617b");
            // таблица прежнего выпуска на месте: её создание лишь отмечено, перевод тела выполнен — набором для PostgreSQL
            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog ORDER BY orderexecuted",
                    String.class)).endsWith("audit-009-quarantine:MARK_RAN",
                            "audit-010-quarantine-payload-bytes-postgresql:EXECUTED")
                    .doesNotContain("audit-010-quarantine-payload-bytes-h2:EXECUTED");

            // повторная миграция ничего не повторяет
            AuditStoreTestDatabase.migrateAudit(audit);
            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog ORDER BY orderexecuted",
                    String.class)).endsWith("audit-009-quarantine:MARK_RAN",
                            "audit-010-quarantine-payload-bytes-postgresql:EXECUTED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_quarantine", Long.class)).isEqualTo(2L);
        } finally {
            dropDatabase(databaseName);
        }
    }

    /** Ещё одна база в том же контейнере: так выглядит отдельная физическая база аудита. */
    private static String newDatabase() {
        String databaseName = "audit_" + Long.toUnsignedString(System.nanoTime(), 36);
        new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()))
                .execute("CREATE DATABASE " + databaseName);
        return databaseName;
    }

    private static void dropDatabase(String databaseName) {
        var owner = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        owner.execute("DROP DATABASE " + databaseName + " WITH (FORCE)");
    }

    private static DataSource database(String databaseName) {
        String url = POSTGRES.getJdbcUrl().replaceFirst("^(jdbc:postgresql://[^/]+/)[^?]+", "$1" + databaseName);
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** Строка, записанная прежним выпуском: номер и время — умолчаниями той таблицы. */
    private static void insertLegacyRow(JdbcTemplate jdbc, UUID id, String userId) {
        insertRow(jdbc, "user_activity_events", id, userId);
    }

    private static void insertRow(JdbcTemplate jdbc, String table, UUID id, String userId) {
        jdbc.update("INSERT INTO " + table + " (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)"
                + " VALUES (?, now(), ?, ?, 'LOGIN', 'auth.login', 'SUCCESS', 1)", id, userId, userId);
    }

    private static final String APP_ROLE = "hgsdlc_app_test";

    /**
     * Настоящий скрипт роли приложения выполняется psql без ошибок и выдаёт роли права на схему журнала:
     * условные права в нём собраны через {@code \\gset} и {@code \\if} — внутри dollar-кавычек psql
     * переменные не подставляет, и такой блок падает по синтаксисе на первом старте postgres в Compose.
     */
    @Test
    void applicationRoleScriptRunsUnderPsqlAndGrantsTheAuditSchema() throws Exception {
        var owner = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(owner);
        dropRole(new JdbcTemplate(owner));
        String role = APP_ROLE.toLowerCase(Locale.ROOT);
        POSTGRES.copyFileToContainer(MountableFile.forHostPath(repositoryFile("deploy/sql/app-role.sh")),
                "/tmp/app-role.sh");

        var first = POSTGRES.execInContainer("env", "POSTGRES_APP_USER=" + role, "POSTGRES_APP_PASSWORD=app-secret",
                "bash", "/tmp/app-role.sh");
        assertThat(first.getExitCode()).as("stdout=%s stderr=%s", first.getStdout(), first.getStderr()).isZero();

        var ownerJdbc = new JdbcTemplate(owner);
        assertThat(ownerJdbc.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname = ?", Integer.class, role))
                .as("stdout=%s stderr=%s", first.getStdout(), first.getStderr())
                .isEqualTo(1);
        assertThat(ownerJdbc.queryForList("""
                SELECT privilege_type FROM information_schema.role_table_grants
                WHERE grantee = ? AND table_schema = 'audit' AND table_name = 'user_activity_event_refs'
                ORDER BY 1
                """, String.class, role)).containsExactly("INSERT", "SELECT");
        // удалить строку роль приложения не может: удаляет только роль очистки
        assertThat(ownerJdbc.queryForList("""
                SELECT privilege_type FROM information_schema.role_table_grants
                WHERE grantee = ? AND table_schema = 'audit' AND table_name = 'user_activity_events'
                ORDER BY 1
                """, String.class, role)).containsExactly("INSERT", "SELECT");
        // пользоваться последовательностями журнал даёт обе: номера событий и записи карантина
        assertThat(ownerJdbc.queryForList("""
                SELECT object_name FROM information_schema.usage_privileges
                WHERE grantee = ? AND object_schema = 'audit' AND privilege_type = 'USAGE'
                ORDER BY 1
                """, String.class, role)).containsExactly("user_activity_event_seq", "user_activity_quarantine_id_seq");

        // повторный запуск (после миграций — вручную, как велит руководство) проходит без ошибок и ничего не ломает
        var second = POSTGRES.execInContainer("env", "POSTGRES_APP_USER=" + role, "POSTGRES_APP_PASSWORD=app-secret",
                "bash", "/tmp/app-role.sh");
        assertThat(second.getExitCode()).as(second.getStderr()).isZero();
        dropRole(ownerJdbc);
    }

    @Test
    void applicationRoleWorksOnTheAuditSchemaAndCannotUpdateTheJournal() throws Exception {
        var owner = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var ownerJdbc = new JdbcTemplate(owner);
        migrate(owner);
        dropRole(ownerJdbc);
        try {
            ownerJdbc.execute("CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD 'app-secret'");
            ownerJdbc.execute("GRANT CONNECT ON DATABASE " + POSTGRES.getDatabaseName() + " TO " + APP_ROLE);
            // те же права, что выдаёт deploy/sql/app-role.sh
            for (String grant : List.of("GRANT USAGE ON SCHEMA public", "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public",
                    "GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public")) {
                ownerJdbc.execute(grant + " TO " + APP_ROLE);
            }
            for (String grant : auditSchemaGrants()) {
                ownerJdbc.execute(grant);
            }

            var application = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), APP_ROLE, "app-secret");
            var applicationJdbc = new JdbcTemplate(application);

            // запуск приложения на уже мигрированной базе: Liquibase находит всё применённым и ничего не меняет
            migrate(application);
            JournalStores.Fresh store = JournalStores.of(application);
            UUID written = UUID.randomUUID();
            store.store().append(List.of(contractEvent(written, "alice", Instant.parse("2026-12-07T10:15:30Z"))));
            assertThat(applicationJdbc.queryForObject("SELECT user_id FROM audit.user_activity_events WHERE id = ?",
                    String.class, written)).isEqualTo("alice");
            // строка пишется вместе со ссылками: для этого роли приложения хватает прав скрипта
            assertThat(refsOf(applicationJdbc, written)).containsExactly("auth_session:s-1");
            UUID referenced = UUID.randomUUID();
            String run = "run-of-" + referenced;
            store.store().append(List.of(contractEvent(referenced, "dave", Instant.parse("2026-12-07T10:15:33Z"),
                    Map.of("run_id", run))));
            assertThat(refsOf(applicationJdbc, referenced)).containsExactlyInAnyOrder("auth_session:s-1", "run:" + run);
            // и по ссылкам роль приложения журнал читает
            var repository = new JdbcUserActivityRepository(applicationJdbc, applicationJdbc,
                    new TestStoreTransactions(application));
            assertThat(repository.findEvents(new UserActivityEventFilter(
                    null, null, null, null, run, null, null, null, null, null, null), 50))
                    .extracting(UserActivityEventEntity::getId).containsExactly(referenced);
            assertThat(repository.findEvents(new UserActivityEventFilter(
                    null, null, null, null, null, null, null, null, run, null, null), 50))
                    .extracting(UserActivityEventEntity::getId).containsExactly(referenced);

            // новую миграцию роль приложения не выполнит: схему меняет владелец
            assertThatThrownBy(() -> applicationJdbc.execute("ALTER TABLE audit.user_activity_events ADD COLUMN probe int"))
                    .rootCause().hasMessageContaining("must be owner");

            assertThat(ownerJdbc.queryForList("""
                    SELECT table_name || ': ' || string_agg(privilege_type, ',' ORDER BY privilege_type)
                    FROM information_schema.role_table_grants
                    WHERE grantee = ? AND table_schema = 'audit'
                    GROUP BY table_name ORDER BY table_name
                    """, String.class, APP_ROLE)).containsExactly(
                    "user_activity_event_refs: INSERT,SELECT",
                    "user_activity_events: INSERT,SELECT", "user_activity_job_lease: SELECT,UPDATE",
                    "user_activity_quarantine: INSERT,SELECT");
            // записанное событие учётная запись приложения не правит
            assertThatThrownBy(() -> applicationJdbc.update("UPDATE audit.user_activity_events SET user_id = 'mallory' WHERE id = ?", written))
                    .rootCause().hasMessageContaining("permission denied");
            // и строк не удаляет: удаляет только роль очистки
            assertThatThrownBy(() -> applicationJdbc.update("DELETE FROM audit.user_activity_events WHERE id = ?", written))
                    .rootCause().hasMessageContaining("permission denied");
            // ссылки роли не принадлежат: править и удалять их она не может — их снимает база вместе со строкой
            assertThatThrownBy(() -> applicationJdbc.update("DELETE FROM audit.user_activity_event_refs WHERE entity_id = ?", run))
                    .rootCause().hasMessageContaining("permission denied");
            assertThatThrownBy(() -> applicationJdbc.update("UPDATE audit.user_activity_event_refs SET entity_id = 'x' WHERE entity_id = ?", run))
                    .rootCause().hasMessageContaining("permission denied");
            UUID next = UUID.randomUUID();
            store.store().append(List.of(contractEvent(next, "bob", Instant.parse("2026-12-07T10:15:31Z"))));
            ownerJdbc.update("DELETE FROM audit.user_activity_events WHERE id = ?", next);
            store.store().append(List.of(contractEvent(next, "carol", Instant.parse("2026-12-07T10:15:32Z"))));

            // ссылки удалённой строки ушли каскадом: ссылок без своей строки в индексе нет
            assertThat(applicationJdbc.queryForList("SELECT count(*) FROM audit.user_activity_event_refs r"
                    + " WHERE NOT EXISTS (SELECT 1 FROM audit.user_activity_events e WHERE e.seq = r.seq)", Long.class))
                    .containsExactly(0L);

            // скрипт прав повторяем и для shell-версии: те же строки с подстановкой роли выдаёт deploy/sql/app-role.sh
            String shell = Files.readString(repositoryFile("deploy/sql/app-role.sh"));
            for (String grant : auditSchemaGrants()) {
                assertThat(shell).contains(grant.replace(APP_ROLE, ":\"app_user\""));
            }

            // владельцу тот же запрет не мешает: пока приложение подключается им, ограничений нет
            ownerJdbc.update("UPDATE audit.user_activity_events SET user_id = 'alice' WHERE id = ?", written);
        } finally {
            // тесты класса делят один контейнер: роль и её строки убираются
            ownerJdbc.update("DELETE FROM audit.user_activity_events WHERE user_id IN ('alice', 'bob', 'carol', 'dave', 'mallory')");
            dropRole(ownerJdbc);
        }
    }

    private static final String REFS_CHANGELOG = "db/changelog/audit/007-user-activity-event-refs.sql";
    private static final String BACKFILL_CHANGELOG = "db/changelog/audit/008-user-activity-event-refs-backfill.yaml";

    /**
     * Обновление базы, где журнал вёлся до появления индекса ссылок: таблица ссылок создаётся, уникальный
     * индекс seq становится ограничением без перестройки, строки прежних выпусков получают ссылки тем же
     * правилом, что запись, а повторное заполнение ничего не меняет.
     */
    @Test
    void rowsWrittenBeforeTheReferenceIndexGetReferencesOnPostgres() throws Exception {
        String databaseName = newDatabase();
        DataSource audit = database(databaseName);
        try {
            AuditStoreTestDatabase.migrateAudit(audit);
            var jdbc = new JdbcTemplate(audit);
            // база, последний раз мигрировавшая до индекса ссылок: ни таблицы, ни записей о нём в истории,
            // уникальность seq обеспечивал индекс
            jdbc.execute("DROP TABLE audit.user_activity_event_refs");
            jdbc.update("DELETE FROM audit_databasechangelog WHERE filename IN (?, ?)", REFS_CHANGELOG, BACKFILL_CHANGELOG);
            jdbc.execute("ALTER TABLE audit.user_activity_events DROP CONSTRAINT ux_uae_seq");
            jdbc.execute("CREATE UNIQUE INDEX ux_uae_seq ON audit.user_activity_events (seq)");
            UUID team = UUID.randomUUID();
            UUID previousTeam = UUID.randomUUID();
            UUID moved = UUID.randomUUID();
            jdbc.update("INSERT INTO audit.user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action,"
                    + " entity_type, entity_id, result, details_json, schema_version)"
                    + " VALUES (?, now(), 'alice', 'Alice', 'ADMIN_ROLE_CHANGED', 'teams.member_moved', 'user', ?, 'SUCCESS', ?::jsonb, 1)",
                    moved, moved.toString(), "{\"team_id\":{\"old\":\"" + previousTeam + "\",\"new\":\"" + team + "\"}}");
            String indexBefore = jdbc.queryForObject(
                    "SELECT indexdef FROM pg_indexes WHERE schemaname = 'audit' AND indexname = 'ux_uae_seq'", String.class);

            AuditStoreTestDatabase.migrateAudit(audit);

            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog WHERE filename IN (?, ?)"
                    + " ORDER BY orderexecuted", String.class, REFS_CHANGELOG, BACKFILL_CHANGELOG)).containsExactly(
                    "audit-007-seq-unique-constraint-postgresql:EXECUTED", "audit-007-event-refs:EXECUTED",
                    "audit-008-event-refs-backfill:EXECUTED");
            // индекс стал ограничением, не перестраиваясь: ссылка требует от Postgres ограничения, а не индекса
            assertThat(jdbc.queryForList("SELECT constraint_type FROM information_schema.table_constraints"
                    + " WHERE lower(table_name) = 'user_activity_events' AND lower(constraint_name) = 'ux_uae_seq'", String.class))
                    .containsExactly("UNIQUE");
            assertThat(jdbc.queryForObject(
                    "SELECT indexdef FROM pg_indexes WHERE schemaname = 'audit' AND indexname = 'ux_uae_seq'", String.class))
                    .isEqualTo(indexBefore);
            // удаление строки снимает ссылки каскадом
            assertThat(jdbc.queryForList("SELECT confdeltype FROM pg_constraint WHERE contype = 'f'"
                    + " AND conrelid = 'audit.user_activity_event_refs'::regclass", String.class)).containsExactly("c");
            assertThat(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE schemaname = 'audit'"
                    + " AND tablename = 'user_activity_event_refs'", String.class))
                    .containsExactlyInAnyOrder("user_activity_event_refs_pkey", "idx_uaer_entity_seq");
            List<String> movedRefs = List.of("user:" + moved, "team:" + previousTeam, "team:" + team);
            assertThat(refsOf(jdbc, moved)).containsExactlyInAnyOrderElementsOf(movedRefs);

            // повторное заполнение — так его повторяют после поэтапного обновления: строка истории удалена
            jdbc.update("DELETE FROM audit_databasechangelog WHERE filename = ?", BACKFILL_CHANGELOG);
            AuditStoreTestDatabase.migrateAudit(audit);
            assertThat(jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog WHERE filename = ?",
                    String.class, BACKFILL_CHANGELOG)).containsExactly("audit-008-event-refs-backfill:EXECUTED");
            assertThat(refsOf(jdbc, moved)).containsExactlyInAnyOrderElementsOf(movedRefs);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class)).isEqualTo(3L);

            // запись после обновления идёт со ссылками, удаление строки снимает их каскадом
            JournalStores.Fresh fresh = JournalStores.of(audit);
            UserActivityEvent event = contractEvent(UUID.randomUUID(), "carol", Instant.now(), Map.of("run_id", "run-1"));
            fresh.store().append(List.of(event));
            assertThat(refsOf(jdbc, event.id())).containsExactlyInAnyOrder("auth_session:s-1", "run:run-1");
            jdbc.update("DELETE FROM audit.user_activity_events WHERE id = ?", event.id());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class)).isEqualTo(3L);
        } finally {
            dropDatabase(databaseName);
        }
    }

    private static List<String> refsOf(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.id = ?", String.class, id);
    }

    /** Операторы прав из deploy/sql/audit-schema-grants.sql с подставленной ролью приложения; комментарии и проверка отброшены. */
    private static List<String> auditSchemaGrants() throws Exception {
        return Files.readAllLines(repositoryFile("deploy/sql/audit-schema-grants.sql")).stream()
                .map(String::strip)
                .filter(line -> line.startsWith("GRANT "))
                // права роли очистки выдаются отдельно, её переменной у роли приложения нет
                .filter(line -> !line.contains("maintenance_user"))
                // как их выполняет psql: переменная app_user заменяется на имя роли
                .map(line -> line.replace(":\"app_user\"", APP_ROLE))
                .toList();
    }

    /** Файл репозитория от корня: рабочим каталогом задачи бывает и корень сборки, и каталог модуля. */
    private static Path repositoryFile(String relative) {
        Path directory = Path.of("").toAbsolutePath();
        while (directory != null && !Files.isRegularFile(directory.resolve(relative))) {
            directory = directory.getParent();
        }
        assertThat(directory).as("repository file %s", relative).isNotNull();
        return directory.resolve(relative);
    }

    private static void dropRole(JdbcTemplate ownerJdbc) {
        if (Boolean.TRUE.equals(ownerJdbc.queryForObject("SELECT count(*) > 0 FROM pg_roles WHERE rolname = ?",
                Boolean.class, APP_ROLE))) {
            ownerJdbc.execute("DROP OWNED BY " + APP_ROLE);
            ownerJdbc.execute("DROP ROLE " + APP_ROLE);
        }
    }

    /** Схема платформы и следом схема журнала — двумя changelog, у каждого своя история. */
    private static void migrate(DataSource dataSource) throws Exception {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, db).update(new Contexts());
        }
        AuditStoreTestDatabase.migrateAudit(dataSource);
    }

    /** Повторный прогон одного файла changelog журнала: та же история журнала, что у всего changelog. */
    private static void migrateAudit(DataSource dataSource, String changelog) {
        AuditStoreTestDatabase.reapplyAudit(dataSource, changelog);
    }

    private static List<String> columns(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_schema = 'audit' AND table_name = 'user_activity_events'",
                String.class);
    }

    private static UserActivityEvent contractEvent(UUID id, String userId, Instant occurred) {
        return contractEvent(id, userId, occurred, Map.of("session", "s-1"));
    }

    private static UserActivityEvent contractEvent(UUID id, String userId, Instant occurred, Map<String, Object> details) {
        return new UserActivityEvent(null, id, occurred, userId, userId, "LOGIN", "auth.login", "auth_session", "s-1",
                null, null, "SUCCESS", null, "203.0.113.42", null, "POST", "/api/auth/login", "req-1", 200, null,
                false, 1, details, null, null, null, null);
    }

    private static void insertEvent(JdbcTemplate jdbc, UUID id, String userId, String eventType) {
        jdbc.update("""
                INSERT INTO audit.user_activity_events(id, occurred_at, user_id, username_snapshot, event_type, action, result, ip, details_json)
                VALUES (?, now(), ?, ?, ?, 'auth.login', 'SUCCESS', '203.0.113.42', '{"session":"s-1"}')
                """, id, userId, userId.toUpperCase(), eventType);
    }
}
