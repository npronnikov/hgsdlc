package ru.hgd.sdlc.bootstrap;

import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore.MetricSample;

import javax.sql.DataSource;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerSchemaBootstrapTest {
    @ParameterizedTest
    @ValueSource(strings = {
            "--hgsdlc.schema-migrate-only=true",
            "--hgsdlc.schema-target=worker-v2-schema",
            "--spring.liquibase.contexts=worker-v2-cutover"
    })
    void applicationEntryPointRejectsRetiredMigrationOptions(String argument) {
        assertThatThrownBy(() -> {
            try (var context = SpringApplication.from(HgdSdlcApplication::main).run(
                    "--spring.profiles.active=test,test-v2", "--server.port=0", "--hgsdlc.application.role=api",
                    "--spring.datasource.url=" + newDatabase(), argument).getApplicationContext()) {
                // A stale configuration must fail before applying any changes.
            }
        }).hasStackTraceContaining("Use the normal application startup to migrate the cluster schema");
    }

    @ParameterizedTest
    @ValueSource(strings = {"standalone", "api", "worker"})
    void runtimeRefusesUnmigratedDatabaseWhenLiquibaseIsDisabled(String role) {
        assertThatThrownBy(() -> {
            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                    .run("--server.port=0", "--hgsdlc.application.role=" + role, "--spring.liquibase.enabled=false",
                            "--spring.sql.init.mode=never",
                            "--spring.datasource.url=" + newDatabase())) {
                // Every runtime role requires the finalized schema.
            }
        }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
    }

    @Test
    void normalStartupMigratesAnEmptyDatabaseWithoutRegisteringAWorkerInApiRole() {
        try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                .run("--server.port=0", "--hgsdlc.application.role=api",
                        "--spring.datasource.url=" + newDatabase())) {
            assertThat(context.getBean(SpringLiquibase.class).getChangeLog())
                    .isEqualTo("classpath:db/changelog/db.changelog-master.yaml");
            assertThat(context.getBean(SpringLiquibase.class).getContexts()).isNullOrEmpty();
            assertThat(context.getBeanFactory().getBeanDefinition("liquibase").getFactoryBeanName())
                    .startsWith(LiquibaseAutoConfiguration.class.getName());
            assertThat(WorkerSchemaMarkers.schemaComplete(context.getBean(DataSource.class))).isTrue();
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workers", Integer.class)).isZero();
            assertThat(jdbc.queryForList("""
                    SELECT id FROM databasechangelog WHERE id LIKE '140-%' OR id LIKE '143-%'
                    """, String.class)).containsExactly("140-worker-execution-v2-cutover-h2");
        }
    }

    @Test
    void currentRuntimeRequiresCompletionOfAnInterruptedClusterMigration() throws Exception {
        String url = newDatabase() + ";DB_CLOSE_DELAY=-1";
        var dataSource = new DriverManagerDataSource(url, "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        try {
            WorkerSchemaTestDatabase.apply(dataSource, "db.changelog-before-cluster.yaml", null);
            assertThat(WorkerSchemaMarkers.migrationStarted(dataSource)).isFalse();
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
            assertThat(WorkerSchemaMarkers.migrationStarted(dataSource)).isTrue();
            assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isFalse();
            var appliedChanges = jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog");

            assertThatThrownBy(() -> {
                try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                        .run("--server.port=0", "--hgsdlc.application.role=api",
                                "--spring.datasource.url=" + url, "--spring.liquibase.enabled=false")) {
                    // A partially migrated database cannot admit runtime writes.
                }
            }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
            assertThatThrownBy(() -> {
                try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                        .run("--server.port=0", "--hgsdlc.application.role=api",
                                "--spring.datasource.url=" + url, "--spring.liquibase.drop-first=true")) {
                    // Restarting the interrupted migration must preserve its database.
                }
            }).hasStackTraceContaining("spring.liquibase.drop-first is unsupported for worker execution v2 startup");
            assertThat(jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog"))
                    .containsExactlyInAnyOrderElementsOf(appliedChanges);
            assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isFalse();
            assertThat(jdbc.queryForObject("""
                    SELECT setting_value FROM system_settings WHERE setting_key = '_internal.worker_execution_v2_cutover'
                    """, String.class)).isEqualTo("1");
            assertThat(jdbc.queryForObject("""
                    SELECT setting_value FROM system_settings WHERE setting_key = 'runtime.prompt_language'
                    """, String.class)).isEqualTo("en");

            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                    .run("--server.port=0", "--hgsdlc.application.role=api", "--spring.datasource.url=" + url)) {
                assertThat(WorkerSchemaMarkers.schemaComplete(dataSource)).isTrue();
                assertThat(jdbc.queryForList("SELECT id, author, filename, md5sum FROM databasechangelog"))
                        .containsAll(appliedChanges);
                assertThat(jdbc.queryForObject("""
                        SELECT setting_value FROM system_settings WHERE setting_key = 'runtime.prompt_language'
                        """, String.class)).isEqualTo("en");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM run_workers", Integer.class)).isZero();
            }
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    @Test
    void finalSchemaApiReadsRenamedMetricsWithLiquibaseDisabled() {
        String url = newDatabase() + ";DB_CLOSE_DELAY=-1";
        var dataSource = new DriverManagerDataSource(url, "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        try {
            WorkerSchemaTestDatabase.migrate(dataSource);
            UUID sample = UUID.randomUUID();
            OffsetDateTime captured = OffsetDateTime.now().withNano(0);
            UUID incarnation = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO worker_metric_samples(id,captured_at,mem_used_bytes,mem_total_bytes,worker_id,incarnation_id)
                    VALUES (?, ?, 13, 30, 'worker-1', ?)
                    """, sample, captured, incarnation);

            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test", "test-v2")
                    .run("--server.port=0", "--hgsdlc.application.role=api", "--hgsdlc.worker.execution-profile-key=local",
                            "--spring.liquibase.enabled=false", "--spring.datasource.url=" + url)) {
                assertThat(context.getBeansOfType(SpringLiquibase.class)).isEmpty();
                assertThat(context.getBeansOfType(OwnedRunWorkspaceRetention.class)).isEmpty();
                var metrics = context.getBean(ServerMetricStore.class);
                var history = metrics.findHistory("worker-1",
                        captured.toInstant().minusSeconds(1), captured.toInstant().plusSeconds(1), 10);
                assertThat(history.workerId()).isEqualTo("worker-1");
                assertThat(history.latest().incarnationId()).isEqualTo(incarnation);
                assertThat(history.samples()).containsExactly(history.latest());
                metrics.save(new MetricSample(UUID.randomUUID(), Instant.now(), null, 0, 0));
                assertThat(jdbc.queryForObject("SELECT count(*) FROM worker_metric_samples", Integer.class)).isEqualTo(1);
            }
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    private static String newDatabase() {
        return "jdbc:h2:mem:worker-schema-" + UUID.randomUUID() + ";MODE=PostgreSQL";
    }
}
