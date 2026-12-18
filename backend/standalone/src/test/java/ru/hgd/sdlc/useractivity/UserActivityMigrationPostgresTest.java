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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRowHash;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;
import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport.Problem;

import javax.sql.DataSource;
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
        JdbcUserActivityStore store = JournalStores.of(dataSource, null, List.of()).store();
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

    /**
     * Обновление базы, в которой журнал уже ведётся: строки, записанные до появления колонок, получают
     * текущую версию схемы и остаются вне цепочки — их содержимое не переписывается.
     */
    @Test
    void upgradeVersionsExistingRowsAndLeavesThemUnchained() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        migrate(dataSource);
        // база, последний раз мигрировавшая до изменений целостности: их объекты убраны, как будто их не было
        jdbc.execute("ALTER TABLE user_activity_events DROP COLUMN schema_version");
        jdbc.execute("ALTER TABLE user_activity_events DROP COLUMN row_hash");
        jdbc.execute("ALTER TABLE user_activity_events DROP COLUMN prev_hash");
        for (String table : List.of("user_activity_chain_head", "user_activity_chain_gaps", "user_activity_job_lease")) {
            jdbc.execute("DROP TABLE " + table);
        }
        jdbc.update("DELETE FROM databasechangelog WHERE filename = ?", INTEGRITY_CHANGELOG);
        jdbc.update("DELETE FROM databasechangelog WHERE filename = ?", HEAD_BINDING_CHANGELOG);
        UUID oldRow = UUID.randomUUID();
        insertEvent(jdbc, oldRow, "oscar", "LOGIN");
        assertThat(columns(jdbc)).doesNotContain("schema_version", "row_hash", "prev_hash");
        assertThatThrownBy(() -> JournalStores.of(dataSource, null, List.of()).store()
                .append(List.of(contractEvent(UUID.randomUUID(), "alice", Instant.now()))))
                .isInstanceOf(RuntimeException.class);

        migrate(dataSource, INTEGRITY_CHANGELOG);
        // повторное применение ничего не меняет: изменения уже отмечены
        migrate(dataSource, INTEGRITY_CHANGELOG);
        migrate(dataSource, HEAD_BINDING_CHANGELOG);

        assertThat(columns(jdbc)).contains("schema_version", "row_hash", "prev_hash");
        assertThat(jdbc.queryForList("SELECT DISTINCT schema_version FROM user_activity_events", Integer.class))
                .containsExactly(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM user_activity_events WHERE row_hash IS NOT NULL OR prev_hash IS NOT NULL",
                Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT user_id FROM user_activity_events WHERE id = ?", String.class, oldRow))
                .isEqualTo("oscar");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM databasechangelog WHERE filename = ?", Integer.class,
                INTEGRITY_CHANGELOG)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT last_hash FROM user_activity_chain_head", String.class))
                .containsExactly((String) null);
        // колонки подписи головы появились и пусты: голова, которой ещё не двигали, не подписана
        assertThat(headColumns(jdbc)).contains("last_seq", "head_hash", "verified_seq");
        assertThat(jdbc.queryForList("SELECT head_hash FROM user_activity_chain_head", String.class))
                .containsExactly((String) null);
        // тесты класса делят один контейнер, а следующий берёт номер последовательности по счёту строк:
        // старая строка убирается, номер возвращается туда, где был до неё
        jdbc.update("DELETE FROM user_activity_events WHERE id = ?", oldRow);
        jdbc.queryForObject("SELECT setval('user_activity_event_seq', (SELECT max(seq) FROM user_activity_events))",
                Long.class);
    }

    /**
     * Цепочка на настоящем Postgres: параллельные записи строят одну цепочку (блокировка головы
     * держится до коммита и отдаёт обновлённое значение), удаление с отметкой не разрывает её,
     * а изменённая строка замечается. Тесты класса делят один контейнер — свои строки убирает.
     */
    @Test
    void concurrentWritersBuildOneChainAndRemovalWithAMarkKeepsItIntact() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        JournalStores.Fresh fresh = JournalStores.of(dataSource, "pg-key", List.of());
        JdbcTemplate jdbc = fresh.jdbc();
        Map<String, Object> headBefore = jdbc.queryForMap(
                "SELECT last_hash, last_seq, verified_seq, head_hash FROM user_activity_chain_head WHERE id = 1");
        List<UUID> mine = new java.util.concurrent.CopyOnWriteArrayList<>();
        try {
            var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
            try {
                List<java.util.concurrent.Future<?>> writers = new java.util.ArrayList<>();
                for (int thread = 0; thread < 6; thread++) {
                    String writer = "writer" + thread;
                    writers.add(pool.submit(() -> {
                        for (int i = 0; i < 4; i++) {
                            UserActivityEvent event = contractEvent(UUID.randomUUID(), writer,
                                    Instant.parse("2026-12-07T10:15:30.123456Z"));
                            mine.add(event.id());
                            fresh.store().append(List.of(event));
                        }
                    }));
                }
                for (java.util.concurrent.Future<?> writer : writers) {
                    writer.get(60, java.util.concurrent.TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            UserActivityIntegrityReport report = fresh.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
            assertThat(report.algorithm()).isEqualTo("hmac_sha256");
            assertThat(report.verifiedRows()).isEqualTo(24);
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT seq, prev_hash, row_hash FROM user_activity_events WHERE id IN (" + placeholders(mine.size())
                            + ") ORDER BY seq", mine.toArray());
            // каждая строка продолжает предыдущую по номеру, а голова называет последнюю
            assertThat(rows).hasSize(24);
            for (int i = 1; i < rows.size(); i++) {
                assertThat(rows.get(i).get("prev_hash")).isEqualTo(rows.get(i - 1).get("row_hash"));
            }
            assertThat(jdbc.queryForObject("SELECT last_hash FROM user_activity_chain_head", String.class))
                    .isEqualTo(rows.get(rows.size() - 1).get("row_hash"));

            // удаление с отметкой — в одной транзакции, под блокировкой головы, как это делает очистка
            UUID removed = mine.get(10);
            var transaction = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource));
            transaction.executeWithoutResult(status -> {
                fresh.chain().lockHead();
                var row = ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity.builder().id(removed).build();
                jdbc.query("SELECT seq, prev_hash, row_hash FROM user_activity_events WHERE id = ?", result -> {
                    try {
                        row.setSeq(result.getLong("seq"));
                        row.setPrevHash(result.getString("prev_hash"));
                        row.setRowHash(result.getString("row_hash"));
                    } catch (java.sql.SQLException ex) {
                        throw new IllegalStateException(ex);
                    }
                }, removed);
                fresh.chain().markDeleted(List.of(row));
                jdbc.update("DELETE FROM user_activity_events WHERE id = ?", removed);
            });
            UserActivityIntegrityReport afterRemoval = fresh.chain().verify();
            assertThat(afterRemoval.intact()).as(afterRemoval.toString()).isTrue();
            assertThat(afterRemoval.verifiedRows()).isEqualTo(23);
            assertThat(afterRemoval.removedRows()).isEqualTo(1);

            jdbc.update("UPDATE user_activity_events SET result = 'DENIED' WHERE id = ?", mine.get(20));
            assertThat(fresh.chain().verify().problems())
                    .extracting(UserActivityIntegrityReport.Problem::kind).containsExactly("modified");
        } finally {
            jdbc.update("DELETE FROM user_activity_chain_gaps");
            if (!mine.isEmpty()) {
                jdbc.update("DELETE FROM user_activity_events WHERE id IN (" + placeholders(mine.size()) + ")", mine.toArray());
            }
            restoreHead(jdbc, headBefore);
            jdbc.queryForObject("SELECT setval('user_activity_event_seq', (SELECT max(seq) FROM user_activity_events))",
                    Long.class);
        }
    }

    private static void restoreHead(JdbcTemplate jdbc, Map<String, Object> head) {
        jdbc.update("UPDATE user_activity_chain_head SET last_hash = ?, last_seq = ?, verified_seq = ?, head_hash = ? WHERE id = 1",
                head.get("last_hash"), head.get("last_seq"), head.get("verified_seq"), head.get("head_hash"));
    }

    private static List<String> kinds(UserActivityIntegrityReport report) {
        return report.problems().stream().map(Problem::kind).toList();
    }

    private static UUID append(JournalStores.Fresh fresh, String userId) {
        UUID id = UUID.randomUUID();
        fresh.store().append(List.of(contractEvent(id, userId, Instant.now())));
        return id;
    }

    private static long seqOf(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT seq FROM user_activity_events WHERE id = ?", Long.class, id);
    }

    private static String hashOf(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT row_hash FROM user_activity_events WHERE id = ?", String.class, id);
    }

    /** Журнал теста — с чистого листа; прежние голова и положение последовательности возвращаются в конце. */
    private record CleanJournal(JdbcTemplate jdbc, Map<String, Object> head, long lastValue, boolean called)
            implements AutoCloseable {

        static CleanJournal start(DataSource dataSource) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            Map<String, Object> head = jdbc.queryForMap(
                    "SELECT last_hash, last_seq, verified_seq, head_hash FROM user_activity_chain_head WHERE id = 1");
            long lastValue = jdbc.queryForObject("SELECT last_value FROM user_activity_event_seq", Long.class);
            boolean called = jdbc.queryForObject("SELECT is_called FROM user_activity_event_seq", Boolean.class);
            clear(jdbc);
            jdbc.queryForObject("SELECT setval('user_activity_event_seq', 1, false)", Long.class);
            return new CleanJournal(jdbc, head, lastValue, called);
        }

        private static void clear(JdbcTemplate jdbc) {
            jdbc.update("DELETE FROM user_activity_events");
            jdbc.update("DELETE FROM user_activity_chain_gaps");
            jdbc.update("UPDATE user_activity_chain_head SET last_hash = NULL, last_seq = NULL, verified_seq = NULL, "
                    + "head_hash = NULL WHERE id = 1");
        }

        @Override
        public void close() {
            clear(jdbc);
            restoreHead(jdbc, head);
            jdbc.queryForObject("SELECT setval('user_activity_event_seq', ?, ?)", Long.class, lastValue, called);
        }
    }

    /**
     * Усечённый хвост с откатанной головой на настоящем Postgres: последняя строка удалена, голова
     * названа на предыдущую. Подпись головы не сходится (ключа у писавшего нет), а конец цепочки
     * откатился за границу последней успешной проверки.
     */
    @Test
    void tailCutWithTheHeadRolledBackIsCaughtByTheHeadSignature() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JdbcTemplate jdbc = clean.jdbc();
            JournalStores.Fresh keyed = JournalStores.of(dataSource, "pg-key", List.of());
            append(keyed, "alice");
            UUID bob = append(keyed, "bob");
            UUID carol = append(keyed, "carol");
            UserActivityIntegrityReport before = keyed.chain().verify();
            assertThat(before.intact()).as(before.toString()).isTrue();

            jdbc.update("DELETE FROM user_activity_events WHERE id = ?", carol);
            jdbc.update("UPDATE user_activity_chain_head SET last_hash = ?", hashOf(jdbc, bob));

            UserActivityIntegrityReport report = keyed.chain().verify();
            assertThat(report.intact()).as(report.toString()).isFalse();
            assertThat(kinds(report)).contains("head", "truncated");
        }
    }

    /**
     * Без ключа писавший в базу пересчитает и подпись головы: остаётся граница последней
     * успешной проверки — цепочка, конец которой откатился, — нарушение и при верной подписи.
     */
    @Test
    void evenACorrectlyResignedHeadIsCaughtWhenTheChainEndMovedBack() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JdbcTemplate jdbc = clean.jdbc();
            JournalStores.Fresh plain = JournalStores.of(dataSource, null, List.of());
            append(plain, "alice");
            UUID bob = append(plain, "bob");
            append(plain, "carol");
            assertThat(plain.chain().verify().intact()).isTrue();
            // подпись верна: тот же способ, которым подписана голова
            String bobHash = hashOf(jdbc, bob);
            long bobSeq = seqOf(jdbc, bob);
            long verified = jdbc.queryForObject("SELECT verified_seq FROM user_activity_chain_head", Long.class);
            assertThat(verified).isGreaterThan(bobSeq);

            jdbc.update("DELETE FROM user_activity_events WHERE seq > ?", bobSeq);
            jdbc.update("UPDATE user_activity_chain_head SET last_hash = ?, last_seq = ?, head_hash = ?", bobHash, bobSeq,
                    new UserActivityRowHash(null, null).head(bobHash, bobSeq, verified));

            UserActivityIntegrityReport report = plain.chain().verify();
            assertThat(report.intact()).as(report.toString()).isFalse();
            assertThat(kinds(report)).containsExactly("truncated");
        }
    }

    /** Очищенный журнал с обнулённой головой: цепочка не начинается заново — она оборвалась там, где её видели. */
    @Test
    void emptiedJournalWithAResetHeadIsReported() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JournalStores.Fresh keyed = JournalStores.of(dataSource, "pg-key", List.of());
            append(keyed, "alice");
            append(keyed, "bob");
            assertThat(keyed.chain().verify().intact()).isTrue();

            clean.jdbc().update("DELETE FROM user_activity_events");
            clean.jdbc().update("UPDATE user_activity_chain_head SET last_hash = NULL");

            UserActivityIntegrityReport report = keyed.chain().verify();
            assertThat(report.intact()).as(report.toString()).isFalse();
            assertThat(report.verifiedRows()).isZero();
            assertThat(kinds(report)).contains("head", "truncated");
        }
    }

    /** Подделанная строка без хеша после начала цепочки: в ленте она как настоящая, для сверки — нарушение. */
    @Test
    void forgedRowWithoutAHashAfterTheChainStartedIsAProblem() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JdbcTemplate jdbc = clean.jdbc();
            JournalStores.Fresh keyed = JournalStores.of(dataSource, "pg-key", List.of());
            append(keyed, "alice");
            UUID forged = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, ip, user_agent)
                    VALUES (?, now(), 'admin', 'admin', 'LOGIN', 'auth.login', 'SUCCESS', '198.51.100.78', 'forged')
                    """, forged);

            UserActivityIntegrityReport report = keyed.chain().verify();
            assertThat(report.intact()).as(report.toString()).isFalse();
            assertThat(report.unchainedRows()).isEqualTo(1);
            assertThat(report.problems()).anySatisfy(problem -> {
                assertThat(problem.kind()).isEqualTo("unhashed");
                assertThat(problem.seq()).isEqualTo(seqOf(jdbc, forged));
            });
        }
    }

    /** Подделанная строка с правдоподобным хешем в конце и голова, передвинутая на неё: голова не подтверждена подписью. */
    @Test
    void forgedRowWithAMadeUpHashAtTheEndIsReported() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JdbcTemplate jdbc = clean.jdbc();
            JournalStores.Fresh keyed = JournalStores.of(dataSource, "pg-key", List.of());
            append(keyed, "alice");
            String madeUp = "H" + "ab" + ":" + "a".repeat(64);
            UUID forged = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result,
                                                      ip, user_agent, prev_hash, row_hash)
                    VALUES (?, now(), 'admin', 'admin', 'LOGIN', 'auth.login', 'SUCCESS', '198.51.100.78', 'forged',
                            (SELECT last_hash FROM user_activity_chain_head WHERE id = 1), ?)
                    """, forged, madeUp);
            jdbc.update("UPDATE user_activity_chain_head SET last_hash = ?, last_seq = ? WHERE id = 1", madeUp,
                    seqOf(jdbc, forged));

            UserActivityIntegrityReport report = keyed.chain().verify();
            assertThat(report.intact()).as(report.toString()).isFalse();
            assertThat(kinds(report)).contains("head", "unverifiable");
            assertThat(report.verifiedRows()).isEqualTo(2);
        }
    }

    /**
     * Ключ не останавливает писавшего в базу: строки, хешированные без ключа, выше первой строки,
     * подписанной ключом, и голова, подписанная без ключа, — нарушение {@code unkeyed}.
     */
    @Test
    void rowsHashedWithoutTheKeyAboveTheFirstKeyedRowAreReportedAsUnkeyed() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JdbcTemplate jdbc = clean.jdbc();
            JournalStores.Fresh keyed = JournalStores.of(dataSource, "pg-key", List.of());
            for (int i = 1; i <= 3; i++) {
                append(keyed, "keyed-" + i);
            }
            UUID tail = append(keyed, "keyed-4");
            assertThat(keyed.chain().verify().intact()).isTrue();

            // хвост срезан и дописан заново хешем без ключа; голова передвинута и подписана тем же способом
            JournalStores.Fresh unkeyed = JournalStores.of(dataSource, null, List.of());
            jdbc.update("DELETE FROM user_activity_events WHERE seq >= ?", seqOf(jdbc, tail));
            UUID plain = append(unkeyed, "mallory");
            assertThat(jdbc.queryForObject("SELECT head_hash FROM user_activity_chain_head", String.class)).startsWith("S");

            UserActivityIntegrityReport report = keyed.chain().verify();
            assertThat(report.intact()).as(report.toString()).isFalse();
            assertThat(kinds(report)).contains("unkeyed");
            assertThat(report.problems()).anySatisfy(problem -> {
                assertThat(problem.kind()).isEqualTo("unkeyed");
                assertThat(problem.seq()).isEqualTo(seqOf(jdbc, plain));
            });
        }
    }

    /** Смена ключа с сохранением прежнего: строки прежнего ключа сверяются; без ключа — только выше первой строки с ключом. */
    @Test
    void previousKeysKeepKeyedRowsValidWhileOnlyUnkeyedRowsAreRejected() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JournalStores.Fresh first = JournalStores.of(dataSource, "key-1", List.of());
            append(first, "alice");
            append(first, "bob");
            // строка без ключа ниже первой строки с ключом — так выглядит журнал, который вели до задания ключа
            JournalStores.Fresh rotated = JournalStores.of(dataSource, "key-2", List.of("key-1"));
            append(rotated, "carol");

            UserActivityIntegrityReport report = rotated.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
            assertThat(report.problems()).isEmpty();
            // прежний ключ не сохранили: его строки сверить нечем, но изменёнными они не считаются
            assertThat(kinds(JournalStores.of(dataSource, "key-2", List.of()).chain().verify()))
                    .containsOnly("unverifiable");
        }
    }

    /**
     * PostgreSQL не хранит нулевой знак в тексте: раньше один такой знак в любом поле отвергал
     * батч целиком, и тот вставал в очередь повтора навсегда.
     */
    @Test
    void nullCharacterIsDroppedBeforePostgresSeesTheEvent() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JournalStores.Fresh fresh = JournalStores.of(dataSource, "pg-key", List.of());
            UUID id = UUID.randomUUID();
            UserActivityEvent event = new UserActivityEvent(1, id, Instant.now(), "alice", "Al\u0000ice", "LOGIN",
                    "auth.login", "auth_session", "s\u0000-1", "Boss\u0000", null, "SUCCESS", "E\u00001", "203.0.113.42",
                    "curl\u0000/8", "POST", "/lo\u0000gin", "r\u00001", 200, null, false, 1, Map.of("note", "a\u0000b"),
                    "ses\u0000", null, "no\u0000de", "failed\u0000here");

            fresh.store().append(List.of(event));

            List<Map<String, Object>> rows = clean.jdbc().queryForList(
                    "SELECT username_snapshot, entity_title_snapshot, error_code, user_agent, http_path, details_json, "
                            + "source_node, error_message FROM user_activity_events WHERE id = ?", id);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).values()).allSatisfy(value -> assertThat(String.valueOf(value)).doesNotContain("\u0000"));
            assertThat(rows.get(0)).containsEntry("username_snapshot", "Alice").containsEntry("entity_title_snapshot", "Boss")
                    .containsEntry("error_message", "failedhere").containsEntry("details_json", "{\"note\":\"a\\u0000b\"}");
            UserActivityIntegrityReport report = fresh.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
        }
    }

    /**
     * Конфликт не по идентификатору (номер последовательности занят строкой, вставленной вне
     * адаптера) не проходит бесследно: без цели конфликта такая строка молча пропускалась,
     * а голова переезжала на хеш несуществующей строки.
     */
    @Test
    void conflictOnAnotherConstraintRejectsTheBatchInsteadOfSkippingTheRow() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        JournalStores.Fresh fresh = JournalStores.of(dataSource, null, List.of());
        JdbcTemplate jdbc = fresh.jdbc();
        String headBefore = jdbc.queryForObject("SELECT last_hash FROM user_activity_chain_head", String.class);
        // положение последовательности возвращаем как было: остальные тесты класса считают номера по счёту строк
        long lastValue = jdbc.queryForObject("SELECT last_value FROM user_activity_event_seq", Long.class);
        boolean called = jdbc.queryForObject("SELECT is_called FROM user_activity_event_seq", Boolean.class);
        // следующий номер последовательности — тот, что возьмёт адаптер, — занят строкой вне адаптера
        long taken = jdbc.queryForObject("SELECT nextval('user_activity_event_seq')", Long.class) + 1;
        UUID foreign = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                VALUES (?, ?, now(), 'oscar', 'Oscar', 'LOGIN', 'auth.login', 'SUCCESS')
                """, foreign, taken);
        long rowsBefore = jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class);
        try {
            assertThatThrownBy(() -> fresh.store().append(List.of(contractEvent(UUID.randomUUID(), "alice", Instant.now()))))
                    .isInstanceOf(IllegalStateException.class);
            // ничего не вставлено, голова не двигалась
            assertThat(jdbc.queryForObject("SELECT count(*) FROM user_activity_events", Long.class)).isEqualTo(rowsBefore);
            assertThat(jdbc.queryForObject("SELECT last_hash FROM user_activity_chain_head", String.class)).isEqualTo(headBefore);
        } finally {
            jdbc.update("DELETE FROM user_activity_events WHERE id = ?", foreign);
            jdbc.queryForObject("SELECT setval('user_activity_event_seq', ?, ?)", Long.class, lastValue, called);
        }
    }

    /**
     * Очистка удаляет первую строку цепочки: у неё нет предшественника. Отметка такой строки
     * считается и сверяется, цепочка через неё сходится.
     */
    @Test
    void removalOfTheFirstChainedRowKeepsTheChainIntactOnPostgres() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        migrate(dataSource);
        try (var clean = CleanJournal.start(dataSource)) {
            JdbcTemplate jdbc = clean.jdbc();
            JournalStores.Fresh fresh = JournalStores.of(dataSource, "pg-key", List.of());
            UUID alice = append(fresh, "alice");
            UUID bob = append(fresh, "bob");
            var transaction = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource));
            transaction.executeWithoutResult(status -> {
                fresh.chain().lockHead();
                var first = ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity.builder().build();
                jdbc.query("SELECT id, seq, prev_hash, row_hash FROM user_activity_events ORDER BY seq LIMIT 1", result -> {
                    try {
                        first.setId(result.getObject("id", UUID.class));
                        first.setSeq(result.getLong("seq"));
                        first.setPrevHash(result.getString("prev_hash"));
                        first.setRowHash(result.getString("row_hash"));
                    } catch (java.sql.SQLException ex) {
                        throw new IllegalStateException(ex);
                    }
                });
                assertThat(first.getPrevHash()).isNull();
                fresh.chain().markDeleted(List.of(first));
                jdbc.update("DELETE FROM user_activity_events WHERE id = ?", first.getId());
            });

            UserActivityIntegrityReport report = fresh.chain().verify();
            assertThat(report.intact()).as(report.toString()).isTrue();
            assertThat(report.removedRows()).isEqualTo(1);
            assertThat(report.verifiedRows()).isEqualTo(1);
            assertThat(report.fromSeq()).isEqualTo(seqOf(jdbc, bob));
            assertThat(alice).isNotNull();
        }
    }

    /**
     * Усечённый хвост с откатанной головой на настоящем Postgres: последняя строка удалена, голова
     * названа на предыдущую. Подпись головы не сходится (ключа у писавшего нет), а конец цепочки
     * откатился за границу последней успешной проверки.
     */
    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static final String INTEGRITY_CHANGELOG = "db/changelog/152-user-activity-integrity.sql";
    private static final String APP_ROLE = "hgsdlc_app_test";

    /**
     * Отдельная роль приложения (deploy/sql/app-role.sh): миграции выполняет владелец, приложение
     * работает с готовой схемой без прав владельца, а скрипт прав снимает у него UPDATE на таблицу
     * журнала. Владельцем скрипт ничего не даёт — поэтому ужесточение работает только с этой ролью.
     */
    @Test
    void applicationRoleWorksOnTheMigratedSchemaAndLosesUpdateOnTheJournal() throws Exception {
        var owner = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var ownerJdbc = new JdbcTemplate(owner);
        migrate(owner);
        dropRole(ownerJdbc);
        try {
            // те же права, что выдаёт deploy/sql/app-role.sh
            ownerJdbc.execute("CREATE ROLE " + APP_ROLE + " LOGIN PASSWORD 'app-secret'");
            ownerJdbc.execute("GRANT CONNECT ON DATABASE " + POSTGRES.getDatabaseName() + " TO " + APP_ROLE);
            for (String grant : List.of("GRANT USAGE ON SCHEMA public", "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public",
                    "GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public")) {
                ownerJdbc.execute(grant + " TO " + APP_ROLE);
            }
            var application = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), APP_ROLE, "app-secret");
            var applicationJdbc = new JdbcTemplate(application);

            // запуск приложения на уже мигрированной базе: Liquibase находит всё применённым и ничего не меняет
            migrate(application);
            JournalStores.Fresh store = JournalStores.of(application, null, List.of());
            UUID written = UUID.randomUUID();
            store.store().append(List.of(contractEvent(written, "alice", Instant.parse("2026-12-07T10:15:30Z"))));
            assertThat(applicationJdbc.queryForObject("SELECT user_id FROM user_activity_events WHERE id = ?",
                    String.class, written)).isEqualTo("alice");

            // новую миграцию роль приложения не выполнит: схему меняет владелец
            assertThatThrownBy(() -> applicationJdbc.execute("ALTER TABLE user_activity_events ADD COLUMN probe int"))
                    .rootCause().hasMessageContaining("must be owner");

            // скрипт прав от владельца: у роли приложения остаётся добавление, чтение и удаление
            ownerJdbc.execute("REVOKE UPDATE ON TABLE user_activity_events FROM " + APP_ROLE);
            assertThat(ownerJdbc.queryForList("""
                    SELECT string_agg(privilege_type, ', ' ORDER BY privilege_type)
                    FROM information_schema.role_table_grants
                    WHERE grantee = ? AND table_name = 'user_activity_events'
                    """, String.class, APP_ROLE)).containsExactly("DELETE, INSERT, SELECT");
            assertThatThrownBy(() -> applicationJdbc.update("UPDATE user_activity_events SET user_id = 'mallory' WHERE id = ?", written))
                    .rootCause().hasMessageContaining("permission denied");
            UUID next = UUID.randomUUID();
            store.store().append(List.of(contractEvent(next, "bob", Instant.parse("2026-12-07T10:15:31Z"))));
            applicationJdbc.update("DELETE FROM user_activity_events WHERE id = ?", next);

            // владельцу тот же запрет не мешает: пока приложение подключается им, скрипт ничего не даёт
            ownerJdbc.update("UPDATE user_activity_events SET user_id = 'alice' WHERE id = ?", written);
        } finally {
            // тесты класса делят один контейнер: роль и её строки убираются
            ownerJdbc.update("DELETE FROM user_activity_events WHERE user_id IN ('alice', 'mallory')");
            dropRole(ownerJdbc);
        }
    }

    private static void dropRole(JdbcTemplate ownerJdbc) {
        if (Boolean.TRUE.equals(ownerJdbc.queryForObject("SELECT count(*) > 0 FROM pg_roles WHERE rolname = ?",
                Boolean.class, APP_ROLE))) {
            ownerJdbc.execute("DROP OWNED BY " + APP_ROLE);
            ownerJdbc.execute("DROP ROLE " + APP_ROLE);
        }
    }
    private static final String HEAD_BINDING_CHANGELOG = "db/changelog/153-user-activity-chain-head-binding.sql";

    private static void migrate(DataSource dataSource) throws Exception {
        migrate(dataSource, MASTER);
    }

    private static void migrate(DataSource dataSource, String changelog) throws Exception {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(changelog, resources, db).update(new Contexts());
        }
    }

    private static List<String> columns(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'user_activity_events'",
                String.class);
    }

    private static List<String> headColumns(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'user_activity_chain_head'",
                String.class);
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
