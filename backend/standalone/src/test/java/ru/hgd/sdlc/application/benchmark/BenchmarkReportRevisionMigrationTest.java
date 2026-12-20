package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BenchmarkReportRevisionMigrationTest {
    @TempDir Path tempDir;

    @Test
    void migrationPreservesLegacyReportAndAllowsPublishingAnUncheckedRunOnH2() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:report_revision_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        String master;
        try (var resource = getClass().getClassLoader().getResourceAsStream("db/changelog/db.changelog-master.yaml")) {
            master = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        Files.writeString(tempDir.resolve("before-report-revision.yaml"),
                master.replace("  - include:\n      file: db/changelog/156-benchmark-report-revision.sql\n", ""));
        try (var connection = source.getConnection();
             var resources = new CompositeResourceAccessor(new DirectoryResourceAccessor(tempDir),
                     new ClassLoaderResourceAccessor())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            new Liquibase("before-report-revision.yaml", resources, database).update(new Contexts(), new LabelExpression());

            UUID team = UUID.randomUUID(), provider = UUID.randomUUID(), project = UUID.randomUUID();
            UUID basket = UUID.randomUUID(), definition = UUID.randomUUID();
            UUID historical = UUID.randomUUID(), unchecked = UUID.randomUUID(), snapshot = UUID.randomUUID();
            jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,'Report team','ACTIVE',now(),now())", team);
            jdbc.update("""
                    INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                    VALUES (?,'Report SCM','GITHUB',now(),now())
                    """, provider);
            jdbc.update("""
                    INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                    VALUES (?,'Report project','ACTIVE',?,?,now(),now())
                    """, project, team, provider);
            jdbc.update("""
                    INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at)
                    VALUES (?,?,'reference@1','[]','operator',now(),now())
                    """, basket, project);
            jdbc.update("""
                    INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                    VALUES (?,?,?,'{}','operator',now(),now())
                    """, definition, project, basket);
            for (UUID runId : new UUID[]{historical, unchecked}) {
                jdbc.update("""
                        INSERT INTO benchmark_runs(id,benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                            comparison_mode,gate_mode,status,config_json,created_by,created_at,resource_version)
                        VALUES (?,?,?,?,'reference@1','challenger@1','FINAL','AUTOMATIC','COMPLETED','{}','operator',now(),5)
                        """, runId, definition, project, basket);
            }
            jdbc.update("""
                    INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id,version_no,schema_hash,
                        evaluation_ids_json,summary_json,created_at)
                    VALUES (?,?,1,'NO_VALID_EVALUATIONS','[]','{"coverage":0.0}',now())
                    """, snapshot, historical);

            var migration = new Liquibase("db/changelog/db.changelog-master.yaml", resources, database);
            migration.update(new Contexts(), new LabelExpression());
            migration.update(new Contexts(), new LabelExpression());
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM benchmark_runs WHERE report_checked_resource_version IS NULL
                    """, Integer.class)).isEqualTo(2);
            var reports = new BenchmarkReportPublication(jdbc, new ObjectMapper(),
                    new BenchmarkRunQueries(jdbc, new ObjectMapper()), new BenchmarkJudgeDefaults(new ObjectMapper()));
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            assertThat(reports.publishFenced(operation -> tx.execute(ignored -> operation.getAsBoolean())))
                    .isEqualTo(new BenchmarkReportPublication.PublicationSummary(2, 1, 1, 0));
            assertThat(jdbc.queryForList("""
                    SELECT report_checked_resource_version FROM benchmark_runs WHERE resource_version=5
                    """, Long.class)).containsExactly(5L, 5L);
            assertThat(jdbc.queryForList("SELECT id FROM benchmark_comparison_snapshots WHERE benchmark_run_id=?",
                    UUID.class, historical)).containsExactly(snapshot);
            assertThat(jdbc.queryForList("SELECT version_no FROM benchmark_comparison_snapshots WHERE benchmark_run_id=?",
                    Integer.class, unchecked)).containsExactly(1);
            assertThat(reports.publishFenced(operation -> {
                throw new AssertionError("Checked report must not enter the publication fence");
            })).isEqualTo(new BenchmarkReportPublication.PublicationSummary(0, 0, 0, 0));
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }
}
