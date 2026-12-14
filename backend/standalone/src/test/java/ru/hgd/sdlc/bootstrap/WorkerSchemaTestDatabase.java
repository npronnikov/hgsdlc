package ru.hgd.sdlc.bootstrap;

import liquibase.exception.LiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

public final class WorkerSchemaTestDatabase {
    private WorkerSchemaTestDatabase() {}

    public static void migrate(String jdbcUrl, String username, String password) {
        migrate(new DriverManagerDataSource(jdbcUrl, username, password));
    }

    public static void migrate(DataSource dataSource) {
        try {
            apply(dataSource, "db.changelog-worker-execution-v2-cutover.yaml", "worker-v2-cutover");
            apply(dataSource, "db.changelog-worker-execution-v2.yaml", "worker-v2-schema");
        } catch (LiquibaseException ex) {
            throw new IllegalStateException("Could not migrate Worker execution v2 test database", ex);
        }
    }

    static void apply(DataSource dataSource, String file, String context) throws LiquibaseException {
        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:db/changelog/" + file);
        liquibase.setContexts(context);
        liquibase.afterPropertiesSet();
    }
}
