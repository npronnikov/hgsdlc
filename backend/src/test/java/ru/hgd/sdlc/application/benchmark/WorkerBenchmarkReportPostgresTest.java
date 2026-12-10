package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
class WorkerBenchmarkReportPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static DataSourceTransactionManager manager;
    private static TransactionTemplate transaction;

    private final UUID runId = UUID.randomUUID();
    private final UUID judgeId = UUID.randomUUID();
    private final ObjectMapper json = new ObjectMapper();
    private UUID firstEvaluation;
    private UUID secondEvaluation;

    @BeforeAll
    static void migrate() throws Exception {
        var ds = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        jdbc = new JdbcTemplate(ds);
        manager = new DataSourceTransactionManager(ds);
        transaction = new TransactionTemplate(manager);
        migrate(ds, "-cutover", "worker-v2-cutover");
        migrate(ds, "", "worker-v2-schema");
    }

    private static void migrate(DriverManagerDataSource ds, String suffix, String context) throws Exception {
        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(ds);
        liquibase.setChangeLog("classpath:db/changelog/db.changelog-worker-execution-v2" + suffix + ".yaml");
        liquibase.setContexts(context);
        liquibase.afterPropertiesSet();
    }

    @BeforeEach
    void seed() {
        var teamId = UUID.randomUUID();
        var providerId = UUID.randomUUID();
        var projectId = UUID.randomUUID();
        var basketId = UUID.randomUUID();
        var benchmarkId = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Report team " + teamId);
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                VALUES (?,?,'GITHUB',now(),now())
                """, providerId, "Report SCM " + providerId);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Report project " + projectId, teamId, providerId);
        jdbc.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,
                    created_by,created_at,updated_at)
                VALUES (?,?,'reference@1','[]','operator',now(),now())
                """, basketId, projectId);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','operator',now(),now())
                """, benchmarkId, projectId, basketId);
        jdbc.update("""
                INSERT INTO benchmark_runs(id,benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                VALUES (?,?,?,?,'reference@1','challenger@1','FINAL','AUTOMATIC','COMPLETED','{}','operator',now())
                """, runId, benchmarkId, projectId, basketId);
        jdbc.update("""
                INSERT INTO benchmark_judge_configs(id,benchmark_run_id,name,model,instruction,skills_json,
                    subagents_json,schema_json,schema_hash,created_at)
                VALUES (?,?,'Judge','model','instruction','[]','[]','{}','schema',now())
                """, judgeId, runId);
        firstEvaluation = completedCase(1, "READY", 85);
        secondEvaluation = completedCase(2, "UNREACHABLE", 95);
    }

    @Test
    void concurrentPublicationIncludesBothOwnersOnce() throws Exception {
        var reports = reports();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> second = transaction.execute(ignored -> {
                reports.compareIfChanged(runId);
                return startBlockedComparison(executor);
            });
            second.get(10, TimeUnit.SECONDS);
        }

        assertThat(publishedVersions()).containsExactly(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_recommendations WHERE benchmark_run_id=?",
                Integer.class, runId)).isEqualTo(1);
        var report = reports.get(runId);
        assertThat(report.summary().path("total_cases").asInt()).isEqualTo(2);
        assertThat(report.summary().path("coverage").asDouble()).isEqualTo(1.0);
        assertThat(report.summary().path("challenger").path("correctness").asDouble()).isEqualTo(90.0);
        assertThat(report.summary().path("evaluation_ids").get(0).asText()).isEqualTo(firstEvaluation.toString());
        assertThat(report.summary().path("evaluation_ids").get(1).asText()).isEqualTo(secondEvaluation.toString());
        assertThat(report.recommendation().flow()).isEqualTo("challenger@1");
    }

    @Test
    void rechecksParentStatusAfterWaitingForRetry() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> comparison = transaction.execute(ignored -> {
                jdbc.queryForObject("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, runId);
                jdbc.update("UPDATE benchmark_runs SET status='RUNNING' WHERE id=?", runId);
                return startBlockedComparison(executor);
            });
            comparison.get(10, TimeUnit.SECONDS);
        }

        assertThat(publishedVersions()).isEmpty();
    }

    private Future<?> startBlockedComparison(ExecutorService executor) {
        var publisher = reports();
        var publisherPid = new CompletableFuture<Integer>();
        var comparison = executor.submit(() -> transaction.executeWithoutResult(ignored -> {
            publisherPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
            publisher.compareIfChanged(runId);
        }));
        int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
        await().atMost(Duration.ofSeconds(10)).until(() -> publisherPid.isDone() && Boolean.TRUE.equals(
                jdbc.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, holderPid, publisherPid.join())));
        return comparison;
    }

    private UUID completedCase(int ordinal, String workerState, int score) {
        var workerId = "report-" + runId + "-" + ordinal;
        var caseId = UUID.randomUUID();
        var evaluationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid',?,now(),4,'/unmounted/benchmark-workspace','local')
                """, workerId, UUID.randomUUID(), workerState);
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                    feature_request,status,availability_status,worker_id)
                VALUES (?,?,?,?,'{}','case','EVALUATED','HEALTHY',?)
                """, caseId, runId, ordinal, UUID.randomUUID(), workerId);
        String result = """
                {"completeness":95,"correctness":%d,"test_coverage":95,"verdict":"PASS"}
                """.formatted(score);
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,
                    model,instruction_hash,skills_json,subagents_json,challenger_result_json,created_at)
                VALUES (?,?,?,1,'VALID','schema','model','instruction','[]','[]',?,now())
                """, evaluationId, caseId, judgeId, result);
        return evaluationId;
    }

    private List<Integer> publishedVersions() {
        return jdbc.queryForList("""
                SELECT version_no FROM benchmark_comparison_snapshots WHERE benchmark_run_id=? ORDER BY version_no
                """, Integer.class, runId);
    }

    private BenchmarkReportService reports() {
        var defaults = new BenchmarkJudgeDefaults(json);
        var runs = new BenchmarkRunService(jdbc, null, null, null, null, null, json, defaults, null, null, null, null);
        return new BenchmarkReportService(jdbc, json, runs, manager, defaults);
    }
}
