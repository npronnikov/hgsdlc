package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Схема тестовой базы H2: первая база процесса мигрируется Liquibase, каждая следующая восстанавливается
 * снятым с неё сценарием — та же схема, те же истории Liquibase, доли секунды вместо секунд.
 */
class WorkerSchemaTestDatabaseTest {

    private static final String OBJECTS = """
            SELECT TABLE_SCHEMA || '.' || TABLE_NAME FROM INFORMATION_SCHEMA.TABLES
            WHERE TABLE_SCHEMA <> 'INFORMATION_SCHEMA' ORDER BY 1
            """;

    @Test
    void restoredDatabaseHasTheSchemaAndHistoriesOfTheMigratedOne() {
        DataSource migrated = h2("DB_CLOSE_DELAY=-1;MODE=PostgreSQL");
        DataSource restored = h2("LOCK_TIMEOUT=10000;DB_CLOSE_DELAY=-1;MODE=PostgreSQL");
        WorkerSchemaTestDatabase.migrate(migrated);
        JdbcTemplate first = new JdbcTemplate(migrated);
        List<String> migratedObjects = first.queryForList(OBJECTS, String.class);
        assertThat(migratedObjects).hasSizeGreaterThan(100)
                .anySatisfy(name -> assertThat(name.toUpperCase()).endsWith("DATABASECHANGELOG"));

        WorkerSchemaTestDatabase.migrate(restored);
        JdbcTemplate second = new JdbcTemplate(restored);

        assertThat(second.queryForList(OBJECTS, String.class)).isEqualTo(migratedObjects);
        assertThat(second.queryForList("SELECT ID || '|' || MD5SUM FROM databasechangelog ORDER BY ID", String.class))
                .isEqualTo(first.queryForList("SELECT ID || '|' || MD5SUM FROM databasechangelog ORDER BY ID", String.class));
        // обе истории Liquibase — платформы и журнала — со всеми своими строками
        String histories = """
                SELECT TABLE_SCHEMA || '.' || TABLE_NAME FROM INFORMATION_SCHEMA.TABLES
                WHERE TABLE_NAME LIKE '%DATABASECHANGELOG%' ORDER BY 1
                """;
        List<String> historyTables = first.queryForList(histories, String.class);
        assertThat(historyTables).hasSizeGreaterThanOrEqualTo(4);
        for (String historyTable : historyTables) {
            assertThat(second.queryForObject("SELECT COUNT(*) FROM " + historyTable, Long.class))
                    .isEqualTo(first.queryForObject("SELECT COUNT(*) FROM " + historyTable, Long.class));
        }
        // Liquibase на восстановленной базе видит всё применённым и ничего не меняет
        WorkerSchemaTestDatabase.migrate(restored);
        assertThat(second.queryForList(OBJECTS, String.class)).isEqualTo(migratedObjects);
    }

    @Test
    void aDatabaseThatAlreadyHasTablesIsMigratedByLiquibaseNotByTheScript() {
        WorkerSchemaTestDatabase.migrate(h2("DB_CLOSE_DELAY=-1;MODE=PostgreSQL"));
        DataSource withTable = h2("DB_CLOSE_DELAY=-1;MODE=PostgreSQL");
        JdbcTemplate jdbc = new JdbcTemplate(withTable);
        jdbc.execute("CREATE TABLE probe_table (id INT)");

        WorkerSchemaTestDatabase.migrate(withTable);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM runs", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM system_settings", Long.class)).isPositive();
    }

    /** База без {@code DB_CLOSE_DELAY=-1} опустеет, как только закроется последнее соединение: проверяемые базы его имеют. */
    private static DataSource h2(String options) {
        return new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";" + options, "sa", "");
    }

    @Test
    void aDatabaseThatDoesNotOutliveItsConnectionsIsNotAScriptSource() {
        DataSource vanishing = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=0", "sa", "");
        WorkerSchemaTestDatabase.migrate(vanishing);
        // следующая база с теми же режимами получает полную схему, а не пустой сценарий первой
        DataSource next = h2("DB_CLOSE_DELAY=-1;MODE=PostgreSQL;LOCK_TIMEOUT=5000");

        WorkerSchemaTestDatabase.migrate(next);

        assertThat(new JdbcTemplate(next).queryForList(OBJECTS, String.class)).hasSizeGreaterThan(100);
    }
}
