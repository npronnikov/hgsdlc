package ru.hgd.sdlc.bootstrap;

import liquibase.exception.LiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import javax.sql.DataSource;
import java.time.Duration;

public final class WorkerSchemaTestDatabase {
    private WorkerSchemaTestDatabase() {}

    public static void migrate(String jdbcUrl, String username, String password) {
        migrate(new DriverManagerDataSource(jdbcUrl, username, password));
    }

    public static void migrate(DataSource dataSource) {
        try {
            apply(dataSource, "db.changelog-worker-execution-v2-runtime.yaml", "worker-v2-schema");
        } catch (LiquibaseException ex) {
            throw new IllegalStateException("Could not migrate Worker execution v2 test database", ex);
        }
    }

    static void setQueuePollInterval(DataSource dataSource, Duration interval) {
        new JdbcTemplate(dataSource).update("""
                INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                VALUES (?, ?, CURRENT_TIMESTAMP, 'test')
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = excluded.setting_value
                """, SystemJobs.QUEUE_INTERVAL.key(), interval.toString());
    }

    static void apply(DataSource dataSource, String file, String context) throws LiquibaseException {
        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:db/changelog/" + file);
        liquibase.setContexts(context);
        liquibase.afterPropertiesSet();
    }
}
