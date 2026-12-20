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
            apply(dataSource, "db.changelog-master.yaml", null);
        } catch (LiquibaseException ex) {
            throw new IllegalStateException("Could not migrate Worker execution v2 test database", ex);
        }
    }

    public static void setQueuePollInterval(DataSource dataSource, Duration interval) {
        setInterval(dataSource, SystemJobs.QUEUE_INTERVAL.key(), interval);
    }

    public static void setHeartbeatInterval(DataSource dataSource, Duration interval) {
        setInterval(dataSource, SystemJobs.HEARTBEAT_INTERVAL.key(), interval);
    }

    private static void setInterval(DataSource dataSource, String key, Duration interval) {
        var jdbc = new JdbcTemplate(dataSource);
        if (jdbc.update("UPDATE system_settings SET setting_value=? WHERE setting_key=?", interval.toString(), key) == 0) {
            jdbc.update("""
                    INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                    VALUES (?, ?, CURRENT_TIMESTAMP, 'test')
                    """, key, interval.toString());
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
