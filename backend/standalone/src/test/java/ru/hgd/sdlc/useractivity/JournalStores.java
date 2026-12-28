package ru.hgd.sdlc.useractivity;

import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;

import javax.sql.DataSource;
import java.util.UUID;

/** Адаптеры журнала поверх своей базы H2: только схема журнала, без таблиц платформы. */
final class JournalStores {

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
        WorkerSchemaTestDatabase.migrateAudit(dataSource);
    }

    static Fresh of(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new Fresh(dataSource, jdbc, new JdbcUserActivityStore(jdbc, new DataSourceTransactionManager(dataSource)));
    }
}
