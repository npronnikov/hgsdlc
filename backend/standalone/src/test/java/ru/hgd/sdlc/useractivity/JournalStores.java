package ru.hgd.sdlc.useractivity;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRowHash;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

/** Адаптеры журнала поверх своей базы: со всей схемой и с пустой цепочкой. */
final class JournalStores {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    private JournalStores() {
    }

    /** Адаптеры журнала на мигрированной базе; ключ цепочки — какой задан, или без ключа. */
    record Fresh(DataSource dataSource, JdbcTemplate jdbc, JdbcUserActivityChain chain, JdbcUserActivityStore store)
            implements AutoCloseable {
        /** Те же адаптеры на той же базе с другим ключом — так проверка видит базу после смены ключа. */
        Fresh withKeys(String chainKey, List<String> previousKeys) {
            return of(dataSource, chainKey, previousKeys);
        }

        @Override
        public void close() {
            jdbc.execute("SHUTDOWN");
        }
    }

    /** Своя база H2 со всей схемой журнала; ключ цепочки — какой задан, или без ключа. */
    static Fresh freshH2(String chainKey, List<String> previousKeys) throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:journal-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        migrate(dataSource);
        return of(dataSource, chainKey, previousKeys);
    }

    static Fresh of(DataSource dataSource, String chainKey, List<String> previousKeys) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        JdbcUserActivityChain chain = new JdbcUserActivityChain(jdbc, transactions, new UserActivityRowHash(chainKey, previousKeys));
        return new Fresh(dataSource, jdbc, chain, new JdbcUserActivityStore(jdbc, transactions, chain));
    }

    static void migrate(DataSource dataSource) throws Exception {
        try (var resources = new ClassLoaderResourceAccessor();
             var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase(MASTER, resources, database).update(new Contexts());
        }
    }
}
