package ru.hgd.sdlc.useractivity;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityRepository;
import ru.hgd.sdlc.application.useractivity.config.AuditStoreProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.bootstrap.AuditStoreConfiguration;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Подключение журнала к его базе: по умолчанию — база платформы, по настройкам — отдельная
 * физическая база; схему журнала ведёт свой changelog со своей историей и переносит в схему
 * {@code audit} и ту базу, где журнал прежде лежал в основной схеме.
 */
class AuditStoreConfigurationTest {

    private static final List<String> JOURNAL_TABLES = List.of("audit.user_activity_events",
            "audit.user_activity_job_lease", "audit.user_activity_event_refs", "audit.user_activity_quarantine");

    private final AuditStoreConfiguration configuration = new AuditStoreConfiguration();

    @Test
    void byDefaultTheJournalLivesInThePlatformDatabase() throws Exception {
        Platform platform = platform();

        try (AuditStore store = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            // таблицы журнала — в базе платформы, в своей схеме; история журнала — отдельной таблицей
            assertThat(objects(store.jdbc())).containsAll(JOURNAL_TABLES).contains("public.audit_databasechangelog");
            assertThat(history(store.jdbc())).containsExactly("audit-001-schema:EXECUTED", "audit-002-events-h2:EXECUTED",
                    "audit-003-event-contract:EXECUTED", "audit-004-job-lease:EXECUTED",
                    "audit-006-move-h2:MARK_RAN",
                    "audit-007-seq-unique-constraint-h2:EXECUTED", "audit-007-event-refs:EXECUTED",
                    "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:EXECUTED",
                    "audit-010-quarantine-payload-bytes-h2:EXECUTED");
            // пул журнала невелик по умолчанию: писатель, очистка и читатели страницы
            assertThat(store.pool().getMaximumPoolSize()).isEqualTo(8);
        }
    }

    /**
     * Роль очистки задана — открывается третий, маленький пул: удаление строк, аренда и подсчёт квоты идут
     * на нём, а запись и чтение — как прежде. Без роли фоновая работа идёт пулом чтения, то есть ролью приложения.
     */
    @Test
    void purgeRoleRunsTheDeletionOnItsOwnSmallPool() throws Exception {
        Platform platform = platform();
        AuditStoreProperties properties = new AuditStoreProperties();
        properties.setUrl(platform.properties().getUrl());
        properties.setMaintenanceUrl(platform.properties().getUrl());
        properties.setMaintenanceUsername(platform.properties().getUsername());
        properties.setMaintenancePassword(platform.properties().getPassword());

        try (AuditStore store = opened(properties, platform.properties(), migrationsOn())) {
            assertThat(store.purgesWithMaintenanceRole()).isTrue();
            assertThat(store.maintenanceTransactions().purgesWithMaintenanceRole()).isTrue();
            assertThat(store.purgePool().getMaximumPoolSize()).isEqualTo(AuditStoreConfiguration.PURGE_POOL_SIZE);
            assertThat(store.purgePool()).isNotSameAs(store.pool()).isNotSameAs(store.readingPool());
            assertThat(store.maintenance().getDataSource()).isNotSameAs(store.reads().getDataSource())
                    .isNotSameAs(store.jdbc().getDataSource());
            assertThat(store.maintenanceTransactionManager()).isNotSameAs(store.transactions());
            // удаление идёт транзакциями роли очистки и читает удаляемые строки её же соединениями
            UserActivityEvent older = event("alice");
            JournalStores.of(store.dataSource()).store().append(List.of(older));
            assertThat(new JdbcUserActivityRepository(store.reads(), store.maintenance(), store.maintenanceTransactions())
                    .deleteByIdIn(List.of(older.id())).rows()).isOne();
        }
        try (AuditStore store = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            assertThat(store.purgesWithMaintenanceRole()).isFalse();
            assertThat(store.maintenanceTransactions().purgesWithMaintenanceRole()).isFalse();
            assertThat(store.purgePool()).isNull();
            assertThat(store.maintenance().getDataSource()).isSameAs(store.reads().getDataSource());
        }
    }

    // неполная роль очистки — ошибка запуска: очистка не может молча пойти ролью приложения
    @Test
    void incompletePurgeRoleIsAStartupError() {
        Platform platform = platform();
        AuditStoreProperties properties = new AuditStoreProperties();
        properties.setMaintenanceUrl(platform.properties().getUrl());
        assertThatThrownBy(() -> configuration.auditStore(properties, platform.properties(), migrationsOn()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("USER_AUDIT_DB_MAINTENANCE_USERNAME");
        properties.setMaintenanceUrl(" ");
        properties.setMaintenanceUsername("purge");
        assertThatThrownBy(() -> configuration.auditStore(properties, platform.properties(), migrationsOn()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("USER_AUDIT_DB_MAINTENANCE_URL");
    }

    @Test
    void configuredUrlMovesTheJournalIntoItsOwnDatabase() throws Exception {
        Platform platform = platform();
        AuditStoreProperties properties = new AuditStoreProperties();
        properties.setUrl("jdbc:h2:mem:audit-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        properties.setMaximumPoolSize(3);
        properties.setConnectionTimeoutMillis(750);

        try (AuditStore store = opened(properties, platform.properties(), migrationsOn())) {
            // в базе журнала — только журнал: ни одной таблицы платформы там нет
            assertThat(objects(store.jdbc())).containsAll(JOURNAL_TABLES).noneMatch(name -> name.endsWith(".users"));
            assertThat(store.pool().getJdbcUrl()).isEqualTo(properties.getUrl());
            assertThat(store.pool().getMaximumPoolSize()).isEqualTo(3);
            assertThat(store.pool().getConnectionTimeout()).isEqualTo(750);
            // и журнал пишется и читается через это подключение
            JournalStores.of(store.dataSource()).store().append(List.of(event("alice")));
            assertThat(store.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(1);
        }
        // а в базе платформы журнала нет вовсе
        assertThat(objects(platform.jdbc())).noneMatch(name -> name.contains("user_activity"));
    }

    /**
     * На PostgreSQL у записи и чтения разные пределы: соединение записи обрывается вскоре после предела
     * запроса (сокет — с запасом, чтобы сервер успел назвать причину отмены), чтение и фоновая работа —
     * по долгому пределу; адрес с собственными параметрами перекрывает пределы, и это замечается.
     */
    @Test
    void writeConnectionsAreCutShortlyAfterTheQueryLimitAndReadingConnectionsByTheirOwnLimit() {
        // бюджет соединений делится пополам: экземпляр не открывает к базе больше соединений, чем с одним пулом
        assertThat(AuditStoreConfiguration.writePoolSize(8)).isEqualTo(4);
        assertThat(AuditStoreConfiguration.readingPoolSize(8)).isEqualTo(4);
        assertThat(AuditStoreConfiguration.writePoolSize(3)).isEqualTo(2);
        assertThat(AuditStoreConfiguration.readingPoolSize(3)).isEqualTo(2);
        try (HikariDataSource writes = new HikariDataSource(); HikariDataSource reads = new HikariDataSource()) {
            AuditStoreConfiguration.bound(writes, 5_000);
            AuditStoreConfiguration.bound(reads, 900_000);

            assertThat(writes.getDataSourceProperties()).containsEntry("socketTimeout", "7")
                    .containsEntry("options", "-c statement_timeout=5000").containsEntry("reWriteBatchedInserts", "true");
            assertThat(reads.getDataSourceProperties()).containsEntry("socketTimeout", "902")
                    .containsEntry("options", "-c statement_timeout=900000");
        }
        assertThat(AuditStoreConfiguration.urlOverridesLimits("jdbc:postgresql://db:5432/journal?options=-c statement_timeout=0"))
                .isTrue();
        assertThat(AuditStoreConfiguration.urlOverridesLimits("jdbc:postgresql://db:5432/journal&socketTimeout=60"))
                .isTrue();
        assertThat(AuditStoreConfiguration.urlOverridesLimits("jdbc:postgresql://db:5432/journal?currentSchema=audit"))
                .isFalse();
    }

    /** Читатель ограничен на уровне запроса своим пределом, а очистка и сверка — только пределом соединения. */
    @Test
    void readerIsBoundedByItsOwnQueryTimeoutWhileMaintenanceIsNot() throws Exception {
        String url = "jdbc:h2:mem:two-pools-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        HikariDataSource writes = new HikariDataSource();
        writes.setJdbcUrl(url);
        HikariDataSource reads = new HikariDataSource();
        reads.setJdbcUrl(url);
        reads.setMaximumPoolSize(2);

        try (AuditStore store = AuditStore.open(writes, reads, 45_000)) {
            assertThat(store.readingPool()).isSameAs(reads).isNotSameAs(store.pool());
            assertThat(store.reads().getQueryTimeout()).isEqualTo(45);
            assertThat(store.maintenance().getQueryTimeout()).isEqualTo(-1);
            assertThat(store.maintenanceTransactionManager()).isNotSameAs(store.transactions());
            assertThat(store.reads().getDataSource()).isNotSameAs(store.jdbc().getDataSource());
        }
        // один пул — общие соединения: предел читателя всё равно есть
        HikariDataSource single = new HikariDataSource();
        single.setJdbcUrl(url);
        try (AuditStore store = AuditStore.open(single)) {
            assertThat(store.readingPool()).isSameAs(single);
            assertThat(store.reads().getQueryTimeout()).isEqualTo(30);
            assertThat(store.maintenance().getDataSource()).isSameAs(store.jdbc().getDataSource());
        }
    }

    // учётные данные отдельной базы не подменяются учётными данными платформы
    @Test
    void credentialsOfTheSeparateDatabaseAreUsedAsGiven() throws Exception {
        Platform platform = platform();
        String url = "jdbc:h2:mem:audit-own-user-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        AuditStoreProperties own = new AuditStoreProperties();
        own.setUrl(url);
        own.setUsername("auditor");
        own.setPassword("audit-secret");
        try (AuditStore store = opened(own, platform.properties(), migrationsOn())) {
            assertThat(store.jdbc().queryForObject("SELECT CURRENT_USER", String.class)).isEqualToIgnoringCase("auditor");
        }

        AuditStoreProperties inherited = new AuditStoreProperties();
        inherited.setUrl(url);
        inherited.setConnectionTimeoutMillis(250);
        // та же база, но без своих учётных данных: берутся от платформы, и база их не принимает
        assertThatThrownBy(() -> opened(inherited, platform.properties(), migrationsOn()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("activity journal store");
    }

    /**
     * Недоступная база журнала не останавливает запуск: хранилище собрано без обращения к базе и закрыто,
     * пока фоновая нить его не откроет; неудачная попытка называет причину и оставляет его закрытым.
     */
    @Test
    void unreachableStoreDoesNotStopTheStartAndStaysUnavailableWithTheReason() throws Exception {
        Platform platform = platform();
        AuditStoreProperties properties = new AuditStoreProperties();
        properties.setUrl("jdbc:h2:tcp://127.0.0.1:1/audit");
        properties.setConnectionTimeoutMillis(250);

        AuditStore store = configuration.auditStore(properties, platform.properties(), migrationsOn());
        try {
            // старт не ждал базы: хранилище закрыто и чтение отказывает без обращения к ней
            assertThat(store.isReady()).isFalse();
            assertThat(store.unavailableReason()).isEqualTo("not opened yet");
            assertThatThrownBy(() -> store.reads().queryForObject("SELECT 1", Integer.class))
                    .cause().hasMessage("The activity journal store is unavailable: not opened yet");
            // первая попытка фоновой нити закончилась отказом: причина названа, хранилище всё ещё закрыто
            store.start();
            assertThat(store.awaitOpened(Duration.ofSeconds(5))).isFalse();
            assertThat(store.isReady()).isFalse();
            assertThat(store.unavailableReason()).contains("activity journal store");
        } finally {
            store.close();
        }
        // без права менять схему та же проверка ответа базы заканчивается тем же отказом
        AuditStore checking = configuration.auditStore(properties, platform.properties(), migrationsOff());
        try {
            assertThatThrownBy(checking::openNow).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("activity journal store is unreachable");
            assertThat(checking.isReady()).isFalse();
        } finally {
            checking.close();
        }
    }

    // экземпляр без права менять схему (рабочий узел): ждёт готовую схему, но база обязана отвечать
    @Test
    void instanceWithoutMigrationRightsLeavesTheSchemaToAnotherInstance() throws Exception {
        Platform platform = platform();
        AuditStoreProperties properties = new AuditStoreProperties();
        properties.setUrl("jdbc:h2:mem:audit-worker-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");

        try (AuditStore store = opened(properties, platform.properties(), migrationsOff())) {
            assertThat(objects(store.jdbc())).isEmpty();
        }
        try (AuditStore store = opened(properties, platform.properties(), migrationsOn())) {
            assertThat(objects(store.jdbc())).containsAll(JOURNAL_TABLES);
        }
    }

    // база, где журнал вёл прежний выпуск в основной схеме: строки переносятся, создания помечаются выполненными
    @Test
    void legacyLayoutInTheDefaultSchemaIsMovedIntoTheAuditSchema() throws Exception {
        Platform platform = platform();
        JournalStores.migrateLegacyLayout(platform.dataSource());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        platform.jdbc().update("INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)"
                + " VALUES (?, ?, 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS', 1)", first, OffsetDateTime.now());
        platform.jdbc().update("INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)"
                + " VALUES (?, ?, 'bob', 'Bob', 'USER_MUTATION', 'projects.update', 'SUCCESS', 1)", second, OffsetDateTime.now());
        assertThat(objects(platform.jdbc())).contains("public.user_activity_events");

        try (AuditStore store = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            assertThat(store.jdbc().queryForList("SELECT user_id FROM audit.user_activity_events ORDER BY seq", String.class))
                    .containsExactly("alice", "bob");
            assertThat(objects(store.jdbc())).containsAll(JOURNAL_TABLES)
                    .doesNotContain("public.user_activity_events", "public.user_activity_job_lease");
            assertThat(history(store.jdbc())).containsExactly("audit-001-schema:EXECUTED", "audit-002-events-h2:MARK_RAN",
                    "audit-003-event-contract:MARK_RAN", "audit-004-job-lease:MARK_RAN",
                    "audit-006-move-h2:EXECUTED",
                    "audit-007-seq-unique-constraint-h2:EXECUTED", "audit-007-event-refs:EXECUTED",
                    "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:EXECUTED",
                    "audit-010-quarantine-payload-bytes-h2:EXECUTED");
            // номер новой строки продолжает перенесённые, а не начинается заново
            JournalStores.of(store.dataSource()).store().append(List.of(event("carol")));
            assertThat(store.jdbc().queryForList("SELECT user_id FROM audit.user_activity_events ORDER BY seq", String.class))
                    .containsExactly("alice", "bob", "carol");
        }
    }

    // база, уже перенесённая другим экземпляром (своей истории миграций у этого подключения нет): ничего не меняется
    @Test
    void journalAlreadyInTheAuditSchemaIsLeftAsItIs() throws Exception {
        Platform platform = platform();
        JournalStores.migrateLegacyLayout(platform.dataSource());
        UUID row = UUID.randomUUID();
        platform.jdbc().update("INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, schema_version)"
                + " VALUES (?, ?, 'alice', 'Alice', 'LOGIN', 'auth.login', 'SUCCESS', 1)", row, OffsetDateTime.now());
        try (AuditStore first = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            first.jdbc().execute("DROP TABLE audit_databasechangelog");
            first.jdbc().execute("DROP TABLE audit_databasechangelog_lock");
        }

        try (AuditStore store = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            assertThat(store.jdbc().queryForList("SELECT user_id FROM audit.user_activity_events", String.class))
                    .containsExactly("alice");
            assertThat(history(store.jdbc())).containsExactly("audit-001-schema:EXECUTED", "audit-002-events-h2:MARK_RAN",
                    "audit-003-event-contract:MARK_RAN", "audit-004-job-lease:MARK_RAN",
                    "audit-006-move-h2:MARK_RAN",
                    "audit-007-seq-unique-constraint-h2:MARK_RAN", "audit-007-event-refs:MARK_RAN",
                    "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:MARK_RAN",
                    "audit-010-quarantine-payload-bytes-h2:MARK_RAN");
        }
    }

    // строки, записанные выпуском без индекса ссылок, получают ссылки при обновлении — тем же правилом, что запись;
    // повторное заполнение (история миграций утеряна) ничего не меняет
    @Test
    void rowsWrittenBeforeTheReferenceIndexGetTheirReferencesOnUpgrade() throws Exception {
        Platform platform = platform();
        JournalStores.migrateLegacyLayout(platform.dataSource());
        UUID team = UUID.randomUUID();
        UUID previousTeam = UUID.randomUUID();
        UUID moved = UUID.randomUUID();
        UUID plain = UUID.randomUUID();
        insertLegacyRow(platform.jdbc(), moved, "{\"team_id\":{\"old\":\"" + previousTeam + "\",\"new\":\"" + team + "\"},"
                + "\"object_login\":\"alice\"}");
        insertLegacyRow(platform.jdbc(), plain, null);

        List<String> movedRefs = List.of("user:" + moved, "team:" + previousTeam, "team:" + team, "auth_session:s-7");
        try (AuditStore store = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            assertThat(refsOf(store.jdbc(), moved)).containsExactlyInAnyOrderElementsOf(movedRefs);
            assertThat(refsOf(store.jdbc(), plain)).containsExactlyInAnyOrder("user:" + plain, "auth_session:s-7");
            // новая строка пишется адаптером со своими ссылками — заполнять её не нужно
            UserActivityEvent appended = event("carol");
            JournalStores.of(store.dataSource()).store().append(List.of(appended));
            assertThat(refsOf(store.jdbc(), appended.id())).containsExactly("auth_session:s-1");
            store.jdbc().execute("DROP TABLE audit_databasechangelog");
            store.jdbc().execute("DROP TABLE audit_databasechangelog_lock");
        }

        try (AuditStore store = opened(new AuditStoreProperties(), platform.properties(), migrationsOn())) {
            assertThat(history(store.jdbc())).contains("audit-007-event-refs:MARK_RAN", "audit-008-event-refs-backfill:EXECUTED", "audit-009-quarantine:MARK_RAN",
                    "audit-010-quarantine-payload-bytes-h2:MARK_RAN");
            assertThat(refsOf(store.jdbc(), moved)).containsExactlyInAnyOrderElementsOf(movedRefs);
            // moved: объект, две команды и сессия; plain: объект и сессия; carol: объект
            assertThat(store.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class)).isEqualTo(7L);
        }
    }

    /** Строка, записанная прежним выпуском напрямую в таблицу журнала. */
    private static void insertLegacyRow(JdbcTemplate jdbc, UUID id, String detailsJson) {
        jdbc.update("INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, entity_type,"
                + " entity_id, result, details_json, session_id, schema_version)"
                + " VALUES (?, ?, 'alice', 'Alice', 'ADMIN_ROLE_CHANGED', 'teams.member_moved', 'user', ?, 'SUCCESS', ?, 's-7', 1)",
                id, OffsetDateTime.now(), id.toString(), detailsJson);
    }

    private static List<String> refsOf(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.id = ?", String.class, id);
    }

    /** Хранилище, открытое одной попыткой в нити теста, — как его открывает фоновая нить старта. */
    private AuditStore opened(AuditStoreProperties properties, DataSourceProperties platform, Environment environment) {
        AuditStore store = configuration.auditStore(properties, platform, environment);
        try {
            store.openNow();
            return store;
        } catch (RuntimeException failure) {
            store.close();
            throw failure;
        }
    }

    private static MockEnvironment migrationsOn() {
        return new MockEnvironment();
    }

    private static MockEnvironment migrationsOff() {
        return new MockEnvironment().withProperty("spring.liquibase.enabled", "false");
    }

    /** База платформы со схемой платформы и без журнала, и её подключение, от которого журнал берёт резерв. */
    private static Platform platform() {
        String url = "jdbc:h2:mem:platform-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        DataSource dataSource = new DriverManagerDataSource(url, "sa", "");
        JournalStores.migratePlatform(dataSource);
        DataSourceProperties properties = new DataSourceProperties();
        properties.setUrl(url);
        properties.setUsername("sa");
        properties.setPassword("");
        return new Platform(dataSource, new JdbcTemplate(dataSource), properties);
    }

    private static UserActivityEvent event(String userId) {
        return new UserActivityEvent(null, UUID.randomUUID(), OffsetDateTime.now().toInstant(),
                userId, userId, "LOGIN", "auth.login", "auth_session", "s-1", null, null, "SUCCESS", null, "203.0.113.42", null,
                "POST", "/api/auth/login", "req-1", 200, null, false, 1, java.util.Map.of("session", "s-1"), null, null, null, null);
    }

    /** Таблицы и представления базы схемой.имя в нижнем регистре, без служебных схем самой базы. */
    private static List<String> objects(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT lower(table_schema) || '.' || lower(table_name) FROM information_schema.tables"
                + " WHERE lower(table_schema) NOT IN ('information_schema', 'pg_catalog')", String.class);
    }

    private static List<String> history(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT id || ':' || exectype FROM audit_databasechangelog ORDER BY orderexecuted", String.class);
    }

    private record Platform(DataSource dataSource, JdbcTemplate jdbc, DataSourceProperties properties) {
    }
}
