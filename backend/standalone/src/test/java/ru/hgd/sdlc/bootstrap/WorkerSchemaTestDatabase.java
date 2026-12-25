package ru.hgd.sdlc.bootstrap;

import liquibase.exception.LiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;

public final class WorkerSchemaTestDatabase {
    private WorkerSchemaTestDatabase() {}

    /**
     * Сценарий схемы встроенной H2, снятый с первой мигрированной базы процесса: каждая следующая
     * база тестового контекста восстанавливается им за доли секунды вместо прогона Liquibase
     * (около 1,5 с тёплым и 10 с первым в JVM — на каждую загрузку контекста).
     */
    private static final ConcurrentMap<String, List<String>> H2_SCHEMA_SCRIPTS = new ConcurrentHashMap<>();

    public static void migrate(String jdbcUrl, String username, String password) {
        migrate(new DriverManagerDataSource(jdbcUrl, username, password));
    }

    /** Схема платформы и схема журнала действий — у каждой свой changelog и своя история. */
    public static void migrate(DataSource dataSource) {
        String url = jdbcUrl(dataSource);
        String h2Options = h2OptionsKey(url);
        if (h2Options != null) {
            List<String> script = H2_SCHEMA_SCRIPTS.get(h2Options);
            if (script != null && isEmpty(dataSource)) {
                try {
                    runScript(dataSource, script);
                } catch (SQLException ex) {
                    throw new IllegalStateException("Could not restore the migrated schema of the H2 test database", ex);
                }
                return;
            }
        }
        try {
            apply(dataSource, "db.changelog-master.yaml", null);
        } catch (LiquibaseException ex) {
            throw new IllegalStateException("Could not migrate Worker execution v2 test database", ex);
        }
        AuditStoreConfiguration.migrate(dataSource);
        // сценарий снимается только с базы, которая живёт дольше соединения: база без DB_CLOSE_DELAY=-1
        // опустеет к следующему соединению, и сценарий вышел бы пустым
        if (h2Options != null && !H2_SCHEMA_SCRIPTS.containsKey(h2Options) && url != null
                && url.toUpperCase().contains("DB_CLOSE_DELAY=-1")) {
            try {
                List<String> script = scriptOf(dataSource);
                // страховка от пустого сценария: в схеме обязана быть история Liquibase
                if (script.stream().anyMatch(line -> line.toLowerCase().contains("databasechangelog"))) {
                    H2_SCHEMA_SCRIPTS.put(h2Options, script);
                }
            } catch (SQLException unreadable) {
                // сценарий снять не удалось: следующие базы мигрирует Liquibase, как и раньше
            }
        }
    }

    /** Схема журнала действий тем же запуском, что у приложения: changelog журнала и его история. */
    public static void migrateAudit(DataSource dataSource) {
        AuditStoreConfiguration.migrate(dataSource);
    }

    /** Повторный прогон одного файла changelog журнала — для проверок миграций. */
    public static void reapplyAudit(DataSource dataSource, String changelog) {
        AuditStoreConfiguration.apply(dataSource, changelog, null);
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

    private static String jdbcUrl(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            return connection.getMetaData().getURL();
        } catch (SQLException unreadable) {
            return null;
        }
    }

    /**
     * Настройки встроенной базы H2, стоящие после имени базы, — ключ сценария: схема одна для всех
     * баз с теми же режимами. Таймаут блокировки и время жизни базы на схему не влияют и в ключ не входят.
     * Null — не встроенная H2 или адрес не прочитать: базу мигрирует Liquibase.
     */
    private static String h2OptionsKey(String url) {
        if (url == null || !url.startsWith("jdbc:h2:mem:")) {
            return null;
        }
        String rest = url.substring("jdbc:h2:mem:".length());
        int optionsStart = rest.indexOf(';');
        if (optionsStart < 0) {
            return "";
        }
        return Arrays.stream(rest.substring(optionsStart + 1).split(";"))
                .filter(option -> !option.isBlank()
                        && !option.startsWith("LOCK_TIMEOUT") && !option.startsWith("DB_CLOSE_DELAY"))
                .sorted()
                .collect(Collectors.joining(";"));
    }

    private static boolean isEmpty(DataSource dataSource) {
        return Boolean.TRUE.equals(new JdbcTemplate(dataSource).queryForObject(
                "SELECT COUNT(*) = 0 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'", Boolean.class));
    }

    /** Сценарий {@code SCRIPT} мигрированной базы: схема обеих схем, истории Liquibase и данные миграций. */
    private static List<String> scriptOf(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SCRIPT")) {
            List<String> lines = new ArrayList<>();
            while (rows.next()) {
                lines.add(rows.getString(1));
            }
            return lines;
        }
    }

    private static void runScript(DataSource dataSource, List<String> script) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            for (String line : script) {
                // настройки сессии сценария базе не нужны: схема и данные переносятся, режим задан её адресом
                if (line.isBlank() || line.startsWith("--") || line.startsWith("SET ")) {
                    continue;
                }
                statement.execute(line);
            }
        }
    }
}
