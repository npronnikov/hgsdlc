package ru.hgd.sdlc.testing.postgres;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.LiquibaseException;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Контейнер PostgreSQL, общий для всех тестов одной JVM. Поднимается при первом обращении и останавливается
 * с сессией JUnit Platform ({@link PostgresLauncherSessionListener}); shutdown-хук — страховка на случай
 * завершения JVM без закрытия сессии: при {@code TESTCONTAINERS_RYUK_DISABLED} иначе контейнер остался бы
 * в демоне навсегда.
 *
 * <p>Базы создаются из шаблонов {@code CREATE DATABASE ... TEMPLATE}: файлы копируются, журналы миграций
 * выполняются один раз на JVM. Шаблон с миграциями закрыт для подключений, поэтому копирование никогда
 * не ждёт чужой сессии. Подключения для администрирования открываются к {@code postgres} и сразу закрываются.
 */
final class SharedPostgresServer {

    static final String IMAGE = "postgres:16-alpine";
    static final String MIGRATED_TEMPLATE = "hgsdlc_migrated";
    private static final String MASTER_CHANGELOG = "db/changelog/db.changelog-master.yaml";
    /**
     * Журнал действий в базе платформы: тот же запуск, что делает приложение при старте. Имя таблицы истории
     * совпадает с {@code AuditStoreConfiguration}, иначе приложение не увидит применённых изменений и повторит их.
     */
    private static final String AUDIT_CHANGELOG = "db/changelog/audit/db.changelog-audit.yaml";
    private static final String AUDIT_CHANGELOG_TABLE = "audit_databasechangelog";
    private static final Logger log = LoggerFactory.getLogger(SharedPostgresServer.class);
    private static final Object LOCK = new Object();
    private static SharedPostgresServer server;

    private final PostgreSQLContainer<?> container;
    private boolean migratedTemplateReady;

    private SharedPostgresServer() {
        container = new PostgreSQLContainer<>(IMAGE);
    }

    /** Общий контейнер, поднимая его при первом обращении. */
    static SharedPostgresServer get() {
        synchronized (LOCK) {
            if (server == null) {
                SharedPostgresServer started = new SharedPostgresServer();
                started.start();
                server = started;
            }
            return server;
        }
    }

    /** Общий контейнер или null, если он ещё не поднимался или уже остановлен. */
    static SharedPostgresServer current() {
        synchronized (LOCK) {
            return server;
        }
    }

    static SharedPostgresServer require() {
        SharedPostgresServer current = current();
        if (current == null) {
            throw new IllegalStateException("Test database is not started: call start() on the container first");
        }
        return current;
    }

    static void stopIfStarted() {
        SharedPostgresServer started;
        synchronized (LOCK) {
            started = server;
            server = null;
        }
        if (started != null) {
            started.container.stop();
        }
    }

    PostgreSQLContainer<?> container() {
        return container;
    }

    synchronized void createDatabase(String name, boolean migrated) {
        long began = System.nanoTime();
        if (migrated && !migratedTemplateReady) {
            long templateBegan = System.nanoTime();
            admin("CREATE DATABASE " + quote(MIGRATED_TEMPLATE) + " TEMPLATE template0");
            migrate(MIGRATED_TEMPLATE);
            admin("ALTER DATABASE " + quote(MIGRATED_TEMPLATE) + " ALLOW_CONNECTIONS false");
            migratedTemplateReady = true;
            log.info("Test database template {} migrated in {} ms", MIGRATED_TEMPLATE, (System.nanoTime() - templateBegan) / 1_000_000);
        }
        admin("CREATE DATABASE " + quote(name) + " TEMPLATE " + quote(migrated ? MIGRATED_TEMPLATE : "template1"));
        log.info("Test database {} created from {} template in {} ms", name, migrated ? "migrated" : "empty",
                (System.nanoTime() - began) / 1_000_000);
    }

    synchronized void dropDatabase(String name) {
        // WITH (FORCE): контекст теста с пулом соединений кэшируется до конца JVM и соединений не закрывает
        admin("DROP DATABASE IF EXISTS " + quote(name) + " WITH (FORCE)");
    }

    private void start() {
        long began = System.nanoTime();
        container.start();
        Runtime.getRuntime().addShutdownHook(new Thread(SharedPostgresServer::stopIfStarted, "test-postgres-shutdown"));
        log.info("Test PostgreSQL server started in {} ms", (System.nanoTime() - began) / 1_000_000);
    }

    private void migrate(String database) {
        try {
            update(database, MASTER_CHANGELOG, null);
            update(database, AUDIT_CHANGELOG, AUDIT_CHANGELOG_TABLE);
        } catch (SQLException | LiquibaseException ex) {
            throw new IllegalStateException("Could not migrate the test database template", ex);
        }
    }

    /** liquibase.close() закрывает соединение, поэтому на каждый журнал открывается своё. */
    private void update(String database, String changelog, String historyTable) throws SQLException, LiquibaseException {
        try (Connection connection = open(database)) {
            Database db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            if (historyTable != null) {
                db.setDatabaseChangeLogTableName(historyTable);
                db.setDatabaseChangeLogLockTableName(historyTable + "_lock");
            }
            try (Liquibase liquibase = new Liquibase(changelog,
                    new ClassLoaderResourceAccessor(SharedPostgresServer.class.getClassLoader()), db)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    private void admin(String sql) {
        try (Connection connection = open("postgres"); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException ex) {
            throw new IllegalStateException("Could not prepare a test database", ex);
        }
    }

    private Connection open(String database) throws SQLException {
        return DriverManager.getConnection(
                "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                        + "/" + database + "?loggerLevel=OFF",
                container.getUsername(), container.getPassword());
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
