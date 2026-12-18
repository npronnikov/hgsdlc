package ru.hgd.sdlc.bootstrap;

import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerSchemaBootstrapTest {
    @TempDir Path workspace;

    @ParameterizedTest
    @ValueSource(strings = {
            "--hgsdlc.schema-migrate-only=true",
            "--hgsdlc.schema-target=worker-v2-schema",
            "--spring.liquibase.contexts=worker-v2-cutover"
    })
    void applicationEntryPointRejectsRetiredMigrationOptions(String argument) {
        assertThatThrownBy(() -> {
            try (var context = SpringApplication.from(HgdSdlcApplication::main).run(
                    "--spring.profiles.active=test", "--server.port=0", "--hgsdlc.application.role=standalone",
                    "--spring.datasource.url=" + newDatabase(), argument).getApplicationContext()) {
                // A stale configuration must fail before applying any changes.
            }
        }).hasStackTraceContaining("Use the normal application startup to migrate the cluster schema");
    }

    @ParameterizedTest
    @ValueSource(strings = {"standalone", "worker"})
    void runtimeRefusesUnmigratedDatabaseWhenLiquibaseIsDisabled(String role) {
        Class<?> application = "worker".equals(role) ? WorkerApplication.class : HgdSdlcApplication.class;
        assertThatThrownBy(() -> {
            try (var context = StandaloneTestEnvironment.application(application)
                    .run("--server.port=0", "--hgsdlc.application.role=" + role, "--spring.liquibase.enabled=false",
                            "--spring.sql.init.mode=never", "--hgsdlc.scheduler.enabled=false",
                            "--spring.datasource.url=" + newDatabase())) {
                // Every runtime role requires the finalized schema.
            }
        }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
    }

    @Test
    void normalStandaloneStartupMigratesAnEmptyH2DatabaseAndRegistersItsOwner() throws Exception {
        var context = StandaloneTestEnvironment.startPersistentContext(newDatabase(), "sa", "", workspace);
        var lease = context.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
        try (context) {
            assertNormalMasterStartup(context, "140-worker-execution-v2-cutover-h2");
            assertThat(context.getBean(JdbcTemplate.class).queryForList("SELECT worker_id FROM run_workers", String.class))
                    .containsExactly("worker_solo");
        } finally {
            lease.close();
        }
    }

    @Test
    void currentRuntimeRequiresCompletionOfAnInterruptedClusterMigration() throws Exception {
        String url = newDatabase() + ";DB_CLOSE_DELAY=-1";
        var dataSource = new DriverManagerDataSource(url, "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        try {
            var appliedChanges = prepareInterruptedMigration(dataSource);

            assertThatThrownBy(() -> {
                try (var context = StandaloneTestEnvironment.application(HgdSdlcApplication.class)
                        .run("--server.port=0", "--hgsdlc.application.role=standalone",
                                "--spring.datasource.url=" + url, "--spring.liquibase.enabled=false")) {
                    // A partially migrated database cannot admit runtime writes.
                }
            }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
            assertThatThrownBy(() -> {
                try (var context = StandaloneTestEnvironment.application(HgdSdlcApplication.class)
                        .run("--server.port=0", "--hgsdlc.application.role=standalone",
                                "--spring.datasource.url=" + url, "--spring.liquibase.drop-first=true")) {
                    // Restarting the interrupted migration must preserve its database.
                }
            }).hasStackTraceContaining("spring.liquibase.drop-first is unsupported for worker execution v2 startup");
            assertInterruptedMigrationUnchanged(dataSource, appliedChanges);

            var context = StandaloneTestEnvironment.startPersistentContext(url, "sa", "", workspace);
            var lease = context.getBean(WorkerProcessConfiguration.WorkerProcessResources.class).lease();
            try (context) {
                assertCompletedMigration(dataSource, appliedChanges);
                assertThat(jdbc.queryForList("SELECT worker_id FROM run_workers", String.class)).containsExactly("worker_solo");
            } finally {
                lease.close();
            }
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    static void assertNormalMasterStartup(ConfigurableApplicationContext context, String cutoverReceipt) {
        assertThat(context.getBean(SpringLiquibase.class).getChangeLog())
                .isEqualTo("classpath:db/changelog/db.changelog-master.yaml");
        assertThat(context.getBean(SpringLiquibase.class).getContexts()).isNullOrEmpty();
        assertThat(context.getBeanFactory().getBeanDefinition("liquibase").getFactoryBeanName())
                .startsWith(LiquibaseAutoConfiguration.class.getName());
        assertThat(WorkerSchemaMarkers.schemaComplete(context.getBean(DataSource.class))).isTrue();
        assertThat(context.getBean(JdbcTemplate.class).queryForList("""
                SELECT id FROM databasechangelog WHERE id LIKE '140-%' OR id LIKE '143-%'
                """, String.class)).containsExactly(cutoverReceipt);
    }

    static List<Map<String, Object>> prepareInterruptedMigration(DataSource dataSource) throws Exception {
        var jdbc = new JdbcTemplate(dataSource);
        WorkerSchemaTestDatabase.apply(dataSource, "db.changelog-before-cluster.yaml", null);
        assertThat(jdbc.queryForList("""
                SELECT setting_key FROM system_settings WHERE setting_key IN (?, ?, ?)
                """, String.class, WorkerSchemaMarkers.CUTOVER, WorkerSchemaMarkers.SCHEMA, WorkerSchemaMarkers.COMPATIBILITY))
                .isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM server_metric_samples", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM databasechangelog
                WHERE SUBSTRING(id, 1, 4) IN ('138-', '140-', '141-', '142-', '143-', '144-', '145-', '146-')
                """, Integer.class)).isZero();
        jdbc.update("""
                INSERT INTO system_settings(setting_key,setting_value,updated_at,updated_by)
                VALUES ('runtime.prompt_language', 'en', CURRENT_TIMESTAMP, 'test')
                """);
        WorkerSchemaTestDatabase.apply(dataSource, "140-worker-execution-v2-cutover.sql", null);
        assertThat(jdbc.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key=?", String.class,
                WorkerSchemaMarkers.CUTOVER)).isEqualTo("1");
        assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isFalse();
        return jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog");
    }

    static void assertInterruptedMigrationUnchanged(DataSource dataSource, List<Map<String, Object>> appliedChanges) {
        var jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog"))
                .containsExactlyInAnyOrderElementsOf(appliedChanges);
        assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isFalse();
        assertThat(jdbc.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key=?", String.class,
                WorkerSchemaMarkers.CUTOVER)).isEqualTo("1");
        assertPromptLanguagePreserved(jdbc);
    }

    static void assertCompletedMigration(DataSource dataSource, List<Map<String, Object>> appliedChanges) {
        var jdbc = new JdbcTemplate(dataSource);
        assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isTrue();
        assertThat(jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog"))
                .containsAll(appliedChanges);
        assertPromptLanguagePreserved(jdbc);
    }

    private static void assertPromptLanguagePreserved(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("""
                SELECT setting_value FROM system_settings WHERE setting_key = 'runtime.prompt_language'
                """, String.class)).isEqualTo("en");
    }

    private static String newDatabase() {
        return "jdbc:h2:mem:worker-schema-" + UUID.randomUUID() + ";MODE=PostgreSQL";
    }
}
