package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.WorkerRegistryRepositoryImpl;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
class WorkerBenchmarkReportPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DriverManagerDataSource dataSource;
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
        dataSource = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        transaction = new TransactionTemplate(manager);
        migrate(dataSource, "-cutover", "worker-v2-cutover");
        migrate(dataSource, "", "worker-v2-schema");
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
        jdbc.update("UPDATE run_workers SET last_heartbeat_at = clock_timestamp() - interval '1 day', schedule_leader = false");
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

    @Test
    void electedWorkerPublishesBothOwnersOnceAndFreshSuccessorPublishesTheNextVersion() throws Exception {
        var first = worker(1, "120s");
        var second = worker(2, "120s");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var firstElection = executor.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return first.leadership().elect();
            });
            var secondElection = executor.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return second.leadership().elect();
            });
            start.countDown();
            assertThat(firstElection.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(secondElection.get(10, TimeUnit.SECONDS)).isFalse();
        }

        // Once the second case's evaluation is stored, its owner can be offline.
        ageHeartbeat(second);
        var reports = reports();
        reports.compareIfLeader(runId, second.leadership());
        assertThat(publishedVersions()).isEmpty();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> comparison = transaction.execute(ignored -> {
                reports.compareIfLeader(runId, first.leadership());
                return startBlockedComparison(executor,
                        () -> reports().compareIfLeader(runId, first.leadership()));
            });
            comparison.get(10, TimeUnit.SECONDS);
        }
        assertThat(publishedVersions()).containsExactly(1);
        assertThat(reports.get(runId).summary().path("coverage").asDouble()).isEqualTo(1.0);

        jdbc.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,
                    model,instruction_hash,skills_json,subagents_json,created_at)
                SELECT ?,run_case_id,judge_config_id,attempt_no+1,'INVALID',schema_hash,model,instruction_hash,
                    skills_json,subagents_json,clock_timestamp()
                FROM benchmark_evaluations WHERE id=?
                """, UUID.randomUUID(), secondEvaluation);
        ageHeartbeat(first);
        reports.compareIfLeader(runId, first.leadership());
        assertThat(publishedVersions()).containsExactly(1);

        assertThat(second.session().heartbeat()).isTrue();
        assertThat(second.leadership().elect()).isTrue();
        assertThat(first.leadership().elect()).isFalse();
        assertThat(first.session().heartbeat()).isTrue();
        assertThat(first.leadership().elect()).isFalse();
        assertThat(second.leadership().elect()).isTrue();
        reports.compareIfLeader(runId, first.leadership());
        reports.compareCompletedAsLeader(second.leadership());
        reports.compareCompletedAsLeader(second.leadership());
        assertThat(publishedVersions()).containsExactly(1, 2);
        assertThat(reports.get(runId).summary().path("coverage").asDouble()).isEqualTo(0.5);
    }

    @Test
    void successorAndStaleIncarnationCannotPublishUntilTheSuccessorIsElected() {
        var first = worker(1, "120s");
        assertThat(first.leadership().elect()).isTrue();

        var successor = worker(1, "120s");
        assertThat(first.leadership().identity().incarnationId())
                .isNotEqualTo(successor.leadership().identity().incarnationId());
        var reports = reports();
        reports.compareIfLeader(runId, first.leadership());
        reports.compareIfLeader(runId, successor.leadership());
        assertThat(publishedVersions()).isEmpty();
        assertThat(first.leadership().elect()).isFalse();
        assertThat(successor.leadership().elect()).isTrue();
        reports.compareIfLeader(runId, first.leadership());
        assertThat(publishedVersions()).isEmpty();
        reports.compareIfLeader(runId, successor.leadership());
        assertThat(publishedVersions()).containsExactly(1);
    }

    @Test
    void leaderThatExpiresWhileWaitingForTheParentCannotPublish() throws Exception {
        var leader = worker(1, "3s");
        assertThat(leader.leadership().elect()).isTrue();
        try (var executor = Executors.newSingleThreadExecutor()) {
            Future<?> comparison = transaction.execute(ignored -> {
                jdbc.queryForObject("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, runId);
                var blocked = startBlockedComparison(executor,
                        () -> reports().compareIfLeader(runId, leader.leadership()));
                await().atMost(Duration.ofSeconds(6)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT last_heartbeat_at <= clock_timestamp() - interval '3 seconds'
                        FROM run_workers WHERE worker_id=?
                        """, Boolean.class, leader.leadership().identity().workerId())));
                return blocked;
            });
            comparison.get(10, TimeUnit.SECONDS);
        }
        assertThat(publishedVersions()).isEmpty();

        var next = worker(2, "3s");
        assertThat(next.leadership().elect()).isTrue();
        reports().compareIfLeader(runId, next.leadership());
        assertThat(publishedVersions()).containsExactly(1);
    }

    private record ReportWorker(WorkerRegistrationSession session, WorkerScheduleLeadership leadership) {}

    private ReportWorker worker(int ordinal, String staleAfter) {
        var registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(dataSource));
        var session = new WorkerRegistrationSession(workerId(ordinal), URI.create("http://worker.invalid"),
                "/unmounted/benchmark-workspace", "local", registry, () -> 4, () -> true, () -> true);
        session.registerStarting();
        assertThat(session.acknowledgeSettings(1, 4)).isTrue();
        // This fixture constructs the registry directly, so it supplies the transaction for the READY owner claim.
        boolean ready = Boolean.TRUE.equals(transaction.execute(ignored -> session.publishReady(1, identity -> true)));
        assertThat(ready).isTrue();
        var settings = mock(SystemSettingStore.class);
        when(settings.findSetting("runtime.worker.heartbeat-stale-after"))
                .thenReturn(Optional.of(SystemSetting.builder().settingValue(staleAfter).build()));
        return new ReportWorker(session, new WorkerScheduleLeadership(session, registry, settings::findSetting, manager));
    }

    private void ageHeartbeat(ReportWorker worker) {
        jdbc.update("UPDATE run_workers SET last_heartbeat_at = clock_timestamp() - interval '3 minutes' WHERE worker_id=?",
                worker.leadership().identity().workerId());
    }

    private Future<?> startBlockedComparison(ExecutorService executor) {
        return startBlockedComparison(executor, () -> reports().compareIfChanged(runId));
    }

    private Future<?> startBlockedComparison(ExecutorService executor, Runnable publish) {
        var publisherPid = new CompletableFuture<Integer>();
        var comparison = executor.submit(() -> transaction.executeWithoutResult(ignored -> {
            publisherPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
            publish.run();
        }));
        int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
        await().atMost(Duration.ofSeconds(10)).until(() -> publisherPid.isDone() && Boolean.TRUE.equals(
                jdbc.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, holderPid, publisherPid.join())));
        return comparison;
    }

    private UUID completedCase(int ordinal, String workerState, int score) {
        var workerId = workerId(ordinal);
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

    private String workerId(int ordinal) {
        return "report-" + runId + "-" + ordinal;
    }

    private List<Integer> publishedVersions() {
        return jdbc.queryForList("""
                SELECT version_no FROM benchmark_comparison_snapshots WHERE benchmark_run_id=? ORDER BY version_no
                """, Integer.class, runId);
    }

    private BenchmarkReportService reports() {
        var defaults = new BenchmarkJudgeDefaults(json);
        var runs = new BenchmarkRunService(jdbc, null, null, null, null, null, json, defaults, null, null, null, null, null);
        return new BenchmarkReportService(jdbc, json, runs, manager, defaults);
    }
}
