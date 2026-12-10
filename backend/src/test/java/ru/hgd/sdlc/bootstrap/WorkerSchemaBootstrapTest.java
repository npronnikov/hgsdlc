package ru.hgd.sdlc.bootstrap;

import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import javax.sql.DataSource;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerSchemaBootstrapTest {
    @Test
    void schemaCommandRequiresCutoverBeforeStartingTheApplication() {
        assertThatThrownBy(() -> HgdSdlcApplication.main(new String[] {
                "--hgsdlc.schema-migrate-only=true",
                "--hgsdlc.schema-target=worker-v2-schema",
                "--hgsdlc.application.role=irrelevant-to-migration",
                "--spring.liquibase.enabled=false",
                "--spring.datasource.url=" + newDatabase(),
                "--spring.datasource.username=sa"
        })).hasStackTraceContaining("worker-v2-cutover must complete before worker-v2-schema");
    }

    @Test
    void optedInRuntimeRefusesDatabaseWithoutCompletedSchema() {
        assertThatThrownBy(() -> {
            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                    .run("--server.port=0", "--hgsdlc.application.role=api", "--hgsdlc.worker.enabled=true",
                            "--hgsdlc.worker.schema-v2.enabled=true", "--spring.liquibase.enabled=false",
                            "--spring.datasource.url=" + newDatabase())) {
                // Starting the application would expose public API on an unprepared database.
            }
        }).hasStackTraceContaining("Worker execution v2 requires completed cutover and schema migrations");
    }

    @Test
    void applicationStartupRejectsAnExplicitMigrationChangeLog() {
        assertThatThrownBy(() -> {
            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                    .run("--server.port=0", "--spring.datasource.url=" + newDatabase(),
                            "--spring.liquibase.change-log=classpath:db/changelog/db.changelog-worker-execution-v2-cutover.yaml")) {
                // A runtime start must never reach the cutover Liquibase target.
            }
        }).hasStackTraceContaining("Use --hgsdlc.schema-migrate-only=true");
    }

    @Test
    void legacyRuntimeRefusesDatabaseBetweenCutoverAndSchema() throws Exception {
        String url = newDatabase() + ";DB_CLOSE_DELAY=-1";
        var dataSource = new DriverManagerDataSource(url, "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        try {
            apply(dataSource, "db.changelog-master.yaml", null);
            seedCutover(jdbc);
            assertThatThrownBy(() -> {
                try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                        .run("--server.port=0", "--hgsdlc.application.role=api",
                                "--spring.datasource.url=" + url, "--spring.liquibase.drop-first=true")) {
                    // Starting legacy on cleared history would allow it to write incompatible rows.
                }
            }).hasStackTraceContaining("Worker execution v2 migration has started");
            assertThat(jdbc.queryForObject("""
                    SELECT setting_value FROM system_settings WHERE setting_key = '_internal.worker_execution_v2_cutover'
                    """, String.class)).isEqualTo("1");
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    @Test
    void finalSchemaApiReadsRenamedMetricsWithoutRegisteringAWriter() throws Exception {
        String url = newDatabase() + ";DB_CLOSE_DELAY=-1";
        var dataSource = new DriverManagerDataSource(url, "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        try {
            apply(dataSource, "db.changelog-master.yaml", null);
            seedCutover(jdbc);
            apply(dataSource, "138-worker-execution-v2-schema.sql", "worker-v2-schema");
            UUID sample = UUID.randomUUID();
            OffsetDateTime captured = OffsetDateTime.now().withNano(0);
            UUID incarnation = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO worker_metric_samples(id,captured_at,mem_used_bytes,mem_total_bytes,worker_id,incarnation_id)
                    VALUES (?, ?, 13, 30, 'worker-1', ?)
                    """, sample, captured, incarnation);

            try (var context = new SpringApplicationBuilder(HgdSdlcApplication.class).profiles("test")
                    .run("--server.port=0", "--hgsdlc.application.role=api", "--hgsdlc.worker.enabled=true",
                            "--hgsdlc.worker.schema-v2.enabled=true", "--hgsdlc.worker.execution-profile-key=local",
                            "--spring.datasource.url=" + url)) {
                var retention = context.getBean(RunWorkspaceCleanupService.class);
                assertThat(retention.cleanupWorkspaces(null).skipped()).isTrue();
                assertThat(retention.cleanupWorkspacesIfLowDisk("test").skipped()).isTrue();
                var metrics = context.getBean(ServerMetricSampleRepository.class);
                var history = metrics.findHistory("worker-1",
                        captured.toInstant().minusSeconds(1), captured.toInstant().plusSeconds(1), 10);
                assertThat(history.workerId()).isEqualTo("worker-1");
                assertThat(history.latest().incarnationId()).isEqualTo(incarnation);
                assertThat(history.samples()).containsExactly(history.latest());
                metrics.save(ServerMetricSampleEntity.builder().id(UUID.randomUUID()).capturedAt(Instant.now()).build());
                assertThat(jdbc.queryForObject("SELECT count(*) FROM worker_metric_samples", Integer.class)).isEqualTo(1);
            }
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    private static void seedCutover(JdbcTemplate jdbc) {
        jdbc.update("""
                INSERT INTO system_settings(setting_key,setting_value,updated_at,updated_by)
                VALUES ('_internal.worker_execution_v2_cutover', '1', CURRENT_TIMESTAMP, 'test')
                """);
    }

    private static void apply(DataSource dataSource, String file, String context) throws Exception {
        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:db/changelog/" + file);
        liquibase.setContexts(context);
        liquibase.afterPropertiesSet();
    }

    private static String newDatabase() {
        return "jdbc:h2:mem:worker-schema-" + UUID.randomUUID() + ";MODE=PostgreSQL";
    }
}
