package ru.hgd.sdlc.useractivity;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.bootstrap.AuditStoreTestDatabase;

import javax.sql.DataSource;
import java.util.UUID;

/** Адаптеры журнала поверх своей базы со всей схемой. */
final class JournalStores {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    static final String LEGACY_LAYOUT = "db/changelog/legacy-audit/db.changelog-legacy-audit.yaml";

    private JournalStores() {
    }

    /** Адаптеры журнала на мигрированной базе. */
    record Fresh(DataSource dataSource, JdbcTemplate jdbc, JdbcUserActivityStore store) implements AutoCloseable {
        @Override
        public void close() {
            jdbc.execute("SHUTDOWN");
        }
    }

    /** Своя база H2 только со схемой журнала — так выглядит отдельная физическая база аудита. */
    static Fresh freshH2() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:journal-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        migrateJournal(dataSource);
        return of(dataSource);
    }

    /** База журнала, которой заведует changelog журнала (и только он). */
    static void migrateJournal(DataSource dataSource) {
        AuditStoreTestDatabase.migrateAudit(dataSource);
    }

    static Fresh of(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new Fresh(dataSource, jdbc, new JdbcUserActivityStore(jdbc, new DataSourceTransactionManager(dataSource)));
    }

    /** Только схема платформы: так выглядит база, у которой журнал вынесен в свою базу. */
    static void migratePlatform(DataSource dataSource) {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, database).update(new Contexts());
        } catch (Exception ex) {
            throw new IllegalStateException("Could not migrate the platform test database", ex);
        }
    }

    /** Прежняя раскладка: журнал в основной схеме базы, без схемы audit (фиксатор в test-resources). */
    static void migrateLegacyLayout(DataSource dataSource) {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(LEGACY_LAYOUT, resources, database).update(new Contexts());
        } catch (Exception ex) {
            throw new IllegalStateException("Could not create the legacy journal layout", ex);
        }
    }
}
