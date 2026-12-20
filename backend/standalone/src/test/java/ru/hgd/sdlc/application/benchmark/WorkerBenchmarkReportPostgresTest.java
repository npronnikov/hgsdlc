package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerWorkerAdmissionAdapter;
import ru.hgd.sdlc.adapters.persistence.scheduling.JdbcSchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.*;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.bootstrap.ApiSchedulerDomainConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;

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
        WorkerSchemaTestDatabase.migrate(dataSource);
    }

    @BeforeEach
    void seed() {
        // Global report invocations only process the disposable scenario for this test.
        jdbc.update("UPDATE benchmark_runs SET status='CANCELLED' WHERE status='COMPLETED'");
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
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judgeId, runId);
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
        assertThat(checkedVersion()).isEqualTo(resourceVersion());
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
                jdbc.update("UPDATE benchmark_runs SET status='RUNNING', resource_version=resource_version+1 WHERE id=?", runId);
                return startBlockedComparison(executor, () ->
                        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 0, 1, 0)));
            });
            comparison.get(10, TimeUnit.SECONDS);
        }

        assertThat(publishedVersions()).isEmpty();
        assertThat(checkedVersion()).isNull();
        transaction.executeWithoutResult(ignored -> BenchmarkRunCompletion.finishParentIfTerminal(jdbc, runId));
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 1, 0, 0));
        assertThat(checkedVersion()).isEqualTo(resourceVersion());
    }

    @Test
    void globalSchedulerPublishesBothOwnersOnceAndNextInvocationPublishesTheNextVersion() throws Exception {
        var journal = journal();
        var handler = reportHandler();
        var first = scheduledReport(journal);
        var second = scheduledReport(journal);
        try (var executor = new SchedulerInvocationExecutor(journal, List.of(handler), Duration.ofSeconds(30), Duration.ofSeconds(5));
             var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            List<Future<SchedulerExecution>> tasks = List.of(first, second).stream().map(task -> pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return executor.execute(task.invocationId(), SchedulerTarget.global());
            })).toList();
            start.countDown();
            for (var task : tasks) assertThat(task.get(20, TimeUnit.SECONDS).state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
            assertThat(publishedVersions()).containsExactly(1);
            long firstVersion = resourceVersion();
            assertThat(checkedVersion()).isEqualTo(firstVersion);
            assertThat(reports().get(runId).summary().path("coverage").asDouble()).isEqualTo(1.0);
            var unchanged = scheduledReport(journal);
            assertThat(executor.execute(unchanged.invocationId(), SchedulerTarget.global()).result().summary())
                    .isEqualTo(SchedulerJobResult.Summary.EMPTY);
            finishRetry(() -> addAttempt(secondEvaluation, 2, "INVALID", "schema", 0));
            assertThat(resourceVersion()).isEqualTo(firstVersion + 2);
            assertThat(checkedVersion()).isEqualTo(firstVersion);
            var next = scheduledReport(journal);
            assertThat(executor.execute(next.invocationId(), SchedulerTarget.global()).state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
            assertThat(executor.execute(next.invocationId(), SchedulerTarget.global()).state()).isEqualTo(SchedulerExecutionState.SUCCEEDED);
        }
        assertThat(publishedVersions()).containsExactly(1, 2);
        assertThat(checkedVersion()).isEqualTo(resourceVersion());
        assertThat(reports().get(runId).summary().path("coverage").asDouble()).isEqualTo(0.5);
    }

    @Test
    void checksLegacyHistoryOnceWithoutCreatingAnotherSnapshot() {
        compare();
        UUID recommendation = recommendation();
        var decisions = new BenchmarkRecommendationDecision(jdbc);
        transaction.executeWithoutResult(ignored -> decisions.decide(recommendation, "RECOMMEND", "keep choice", "user"));
        long version = resourceVersion();
        jdbc.update("UPDATE benchmark_runs SET report_checked_resource_version=NULL WHERE id=?", runId);

        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 0, 1, 0));
        assertThat(checkedVersion()).isEqualTo(version);
        assertThat(resourceVersion()).isEqualTo(version);
        assertThat(publishedVersions()).containsExactly(1);
        assertThat(recommendation()).isEqualTo(recommendation);
        assertThat(reports().get(runId).decisions()).hasSize(1);
        assertThat(reports().publishFenced(ignored -> {
            throw new AssertionError("Checked report must not enter the publication fence");
        })).isEqualTo(new BenchmarkReportPublication.PublicationSummary(0, 0, 0, 0));
    }

    @Test
    void rechecksCandidateAfterAnotherPublisherMarksTheVersion() {
        var summary = reports().publishFenced(operation -> {
            compare();
            return transaction.execute(ignored -> operation.getAsBoolean());
        });
        assertThat(summary).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 0, 1, 0));
        assertThat(publishedVersions()).containsExactly(1);
        assertThat(checkedVersion()).isEqualTo(resourceVersion());
    }

    @Test
    void newValidAttemptPublishesAndUnchangedRevisionOnlyAdvancesMarker() {
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 1, 0, 0));
        finishRetry(() -> addAttempt(secondEvaluation, 2, "VALID", "schema", 80));
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 1, 0, 0));
        assertThat(reports().get(runId).summary().path("challenger").path("correctness").asDouble()).isEqualTo(82.5);
        long version = resourceVersion();
        finishRetry(() -> {});
        assertThat(checkedVersion()).isEqualTo(version);
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 0, 1, 0));
        assertThat(checkedVersion()).isEqualTo(version + 2);
        assertThat(resourceVersion()).isEqualTo(version + 2);
        assertThat(publishedVersions()).containsExactly(1, 2);
    }

    @Test
    void paginationContinuesAfterFailureAndRetriesOnlyUncheckedRevision() {
        jdbc.update("""
                INSERT INTO benchmark_runs(id,benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                SELECT gen_random_uuid(),benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at
                FROM benchmark_runs CROSS JOIN generate_series(1,101) WHERE id=?
                """, runId);
        UUID broken = jdbc.queryForObject("""
                SELECT id FROM benchmark_runs WHERE status='COMPLETED' ORDER BY id LIMIT 1
                """, UUID.class);
        jdbc.update("UPDATE benchmark_runs SET config_json='invalid' WHERE id=?", broken);

        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(102, 101, 0, 1));
        assertThat(jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE status='COMPLETED' AND report_checked_resource_version IS NULL
                """, UUID.class)).containsExactly(broken);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_comparison_snapshots WHERE benchmark_run_id=?",
                Integer.class, broken)).isZero();
        jdbc.update("UPDATE benchmark_runs SET config_json='{}' WHERE id=?", broken);
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 1, 0, 0));
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(0, 0, 0, 0));
    }

    @Test
    void pendingSelectionUsesPartialIndexWithLargeCheckedHistory() {
        transaction.executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO benchmark_runs(id,benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                        comparison_mode,gate_mode,status,config_json,created_by,created_at,resource_version,
                        report_checked_resource_version)
                    SELECT gen_random_uuid(),benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                        comparison_mode,gate_mode,status,config_json,created_by,created_at,resource_version,resource_version
                    FROM benchmark_runs CROSS JOIN generate_series(1,10000) WHERE id=?
                    """, runId);
            jdbc.execute("ANALYZE benchmark_runs");
            var plan = jdbc.queryForList("""
                    EXPLAIN (ANALYZE, BUFFERS)
                    SELECT id FROM benchmark_runs WHERE status='COMPLETED'
                      AND (report_checked_resource_version IS NULL OR report_checked_resource_version <> resource_version)
                      AND id>?
                    ORDER BY id LIMIT 100
                    """, String.class, new UUID(0, 0));
            assertThat(String.join("\n", plan)).contains("idx_benchmark_report_pending");
            status.setRollbackOnly();
        });
    }

    @Test
    void replacementSchedulerGenerationRejectsTheExpiredPublisher() {
        var journal = journal();
        var task = scheduledReport(journal);
        var old = journal.claim(task.invocationId(), SchedulerTarget.global(), Duration.ofSeconds(30)).lease();
        assertThat(journal.claim(task.invocationId(), SchedulerTarget.global(), Duration.ofSeconds(30)).accepted()).isFalse();
        expireInvocation(task.invocationId());
        var next = journal.claim(task.invocationId(), SchedulerTarget.global(), Duration.ofSeconds(30)).lease();
        assertThat(next.generation()).isGreaterThan(old.generation());

        assertThatThrownBy(() -> reports().publishFenced(operation -> journal.inFence(old, operation::getAsBoolean)))
                .isInstanceOf(SchedulerLeaseLostException.class);
        assertThat(publishedVersions()).isEmpty();
        assertThat(checkedVersion()).isNull();
        reports().publishFenced(operation -> journal.inFence(next, operation::getAsBoolean));
        assertThat(publishedVersions()).containsExactly(1);
        assertThat(checkedVersion()).isEqualTo(resourceVersion());
        finishRetry(() -> {});
        assertThatThrownBy(() -> reports().publishFenced(operation -> journal.inFence(old, operation::getAsBoolean)))
                .isInstanceOf(SchedulerLeaseLostException.class);
        assertThat(checkedVersion()).isLessThan(resourceVersion());
    }

    @Test
    void publicationHoldsTheGenerationFenceUntilTheBlockedParentTransactionCommits() throws Exception {
        var journal = journal();
        var task = scheduledReport(journal);
        var first = journal.claim(task.invocationId(), SchedulerTarget.global(), Duration.ofSeconds(3)).lease();
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<?>[] successor = new Future<?>[1];
            Future<?> comparison = transaction.execute(ignored -> {
                jdbc.queryForObject("SELECT id FROM benchmark_runs WHERE id=? FOR UPDATE", UUID.class, runId);
                var blocked = startBlockedComparison(pool,
                        () -> reports().publishFenced(operation -> journal.inFence(first, operation::getAsBoolean)));
                await().atMost(Duration.ofSeconds(6)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT lease_expires_at<=clock_timestamp() FROM scheduler_job_executions WHERE invocation_id=?
                        """, Boolean.class, task.invocationId())));
                successor[0] = pool.submit(() -> journal.claim(task.invocationId(), SchedulerTarget.global(), Duration.ofSeconds(30)));
                try {
                    successor[0].get(250, TimeUnit.MILLISECONDS);
                    throw new AssertionError("Replacement entered the current generation business fence");
                } catch (java.util.concurrent.TimeoutException expected) {
                    assertThat(publishedVersions()).isEmpty();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
                return blocked;
            });
            comparison.get(10, TimeUnit.SECONDS);
            var replacement = (SchedulerExecution.Claim) successor[0].get(10, TimeUnit.SECONDS);
            assertThat(replacement.accepted()).isTrue();
            assertThat(publishedVersions()).containsExactly(1);
            reports().publishFenced(operation -> journal.inFence(replacement.lease(), operation::getAsBoolean));
            assertThat(publishedVersions()).containsExactly(1);
            assertThat(checkedVersion()).isEqualTo(resourceVersion());
            finishRetry(() -> {});
            assertThatThrownBy(() -> reports().publishFenced(operation -> journal.inFence(first, operation::getAsBoolean)))
                    .isInstanceOf(SchedulerLeaseLostException.class);
            assertThat(checkedVersion()).isLessThan(resourceVersion());
        }
    }

    private JdbcSchedulerInvocationJournal journal() {
        var registry = new WorkerRegistryRepositoryImpl(new NamedParameterJdbcTemplate(dataSource),
                mock(WorkerSettingQueries.class));
        return new JdbcSchedulerInvocationJournal(jdbc, manager, new SchedulerWorkerAdmissionAdapter(registry));
    }

    private ScheduledJobHandler reportHandler() {
        return ReflectionTestUtils.invokeMethod(new ApiSchedulerDomainConfiguration(), "scheduledBenchmarkReport",
                jdbc, json, new BenchmarkRunQueries(jdbc, json), new BenchmarkJudgeDefaults(json));
    }

    private SchedulerTaskData scheduledReport(JdbcSchedulerInvocationJournal journal) {
        var task = SchedulerTaskData.create(SchedulerJobName.BENCHMARK_REPORT, null, Instant.now());
        journal.createOrRead(task);
        return task;
    }

    private void expireInvocation(UUID invocationId) {
        jdbc.update("UPDATE scheduler_job_executions SET lease_expires_at=clock_timestamp()-interval '1 second' WHERE invocation_id=?", invocationId);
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
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,
                    model,instruction_hash,skills_json,subagents_json,reference_result_json,challenger_result_json,created_at)
                VALUES (?,?,?,1,'VALID','schema','model','instruction','[]','[]',?, ?,now())
                """, evaluationId, caseId, judgeId, metrics(70), metrics(score));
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

    @Test
    void latestInvalidAttemptRemovesPreviousScoreAndReducesCoverageWithoutChangingDecision() {
        setScore(firstEvaluation, 80);
        setScore(secondEvaluation, 100);
        compare();
        UUID recommendation = recommendation();
        var decisions = new BenchmarkRecommendationDecision(jdbc);
        transaction.executeWithoutResult(ignored -> decisions.decide(recommendation, "RECOMMEND", "keep choice", "user"));
        assertThat(reports().get(runId).summary().path("coverage").asDouble()).isEqualTo(1.0);
        assertThat(reports().get(runId).summary().path("challenger").path("correctness").asDouble()).isEqualTo(90.0);
        addAttempt(secondEvaluation, 2, "INVALID", "schema", 0);
        compare();
        var report = reports().get(runId);
        assertThat(report.summary().path("coverage").asDouble()).isEqualTo(0.5);
        assertThat(report.summary().path("comparable_cases").asInt()).isEqualTo(1);
        assertThat(report.summary().path("challenger").path("correctness").asDouble()).isEqualTo(80.0);
        assertThat(report.summary().path("excluded_cases").get(0).path("case_id").asText()).isEqualTo(caseFor(secondEvaluation).toString());
        assertThat(report.recommendation().flow()).isNull();
        assertThat(report.decisions()).hasSize(1);
        assertThat(report.decisions().getFirst().decision()).isEqualTo("RECOMMEND");
    }

    @Test
    void latestValidAttemptReplacesOldScoresInsteadOfDoubleCounting() {
        setScore(firstEvaluation, 80);
        setScore(secondEvaluation, 100);
        compare();
        addAttempt(secondEvaluation, 2, "VALID", "schema", 80);
        compare();
        var summary = reports().get(runId).summary();
        assertThat(summary.path("comparable_cases").asInt()).isEqualTo(2);
        assertThat(summary.path("challenger").path("correctness").asDouble()).isEqualTo(80.0);
        assertThat(publishedVersions()).containsExactly(1, 2);
    }

    @Test
    void incompatibleSchemasCannotPublishPartialSnapshotOrRecommendation() {
        jdbc.update("UPDATE benchmark_evaluations SET schema_hash='schema-a' WHERE id=?", firstEvaluation);
        jdbc.update("UPDATE benchmark_evaluations SET schema_hash='schema-b' WHERE id=?", secondEvaluation);
        assertThatThrownBy(this::compare).isInstanceOf(ConflictException.class);
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 0, 0, 1));
        assertThat(checkedVersion()).isNull();
        assertThat(publishedVersions()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_recommendations WHERE benchmark_run_id=?", Integer.class, runId)).isZero();
    }

    @Test
    void rollbackOfReportMarkerAlsoRollsBackSnapshotAndRecommendation() {
        jdbc.execute("""
                ALTER TABLE benchmark_runs ADD CONSTRAINT test_report_marker_failure
                CHECK (report_checked_resource_version IS NULL OR status <> 'COMPLETED') NOT VALID
                """);
        try {
            assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 0, 0, 1));
            assertThat(checkedVersion()).isNull();
            assertThat(publishedVersions()).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_recommendations WHERE benchmark_run_id=?",
                    Integer.class, runId)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE benchmark_runs DROP CONSTRAINT test_report_marker_failure");
        }
        assertThat(publish()).isEqualTo(new BenchmarkReportPublication.PublicationSummary(1, 1, 0, 0));
        assertThat(checkedVersion()).isEqualTo(resourceVersion());
    }

    @Test
    void noValidResultsProduceZeroCoverageAndNoRecommendation() {
        jdbc.update("UPDATE benchmark_evaluations SET status='INVALID' WHERE id=?", firstEvaluation);
        jdbc.update("UPDATE benchmark_evaluations SET status='INTERRUPTED' WHERE id=?", secondEvaluation);
        jdbc.update("UPDATE benchmark_run_cases SET status='EVALUATION_FAILED' WHERE benchmark_run_id=?", runId);
        compare();
        compare();
        var report = reports().get(runId);
        assertThat(report.summary().path("coverage").asDouble()).isZero();
        assertThat(report.summary().path("challenger").path("correctness").isNull()).isTrue();
        assertThat(report.recommendation()).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_recommendations WHERE benchmark_run_id=?", Integer.class, runId)).isZero();
        assertThat(publishedVersions()).containsExactly(1);
    }

    @Test
    void decisionSurvivesNewRecommendationsAndCannotBeRepeated() {
        var decisions = new BenchmarkRecommendationDecision(jdbc);
        UUID original = insertRecommendation(1, "reference@1");
        var saved = transaction.execute(ignored -> decisions.decide(original, "REJECT", "Use candidate", "reviewer"));
        UUID next = insertRecommendation(2, "candidate@2");
        var recorded = reports().get(runId).decisions();
        assertThat(recorded).hasSize(1);
        assertThat(recorded.getFirst().id()).isEqualTo(saved.id());
        assertThat(recorded.getFirst().recommendedFlow()).isEqualTo("reference@1");
        assertThat(recorded.getFirst().comment()).isEqualTo("Use candidate");
        assertThatThrownBy(() -> transaction.execute(ignored -> decisions.decide(next, "ACCEPT", "Changed mind", "another-reviewer")))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> transaction.execute(ignored -> decisions.decide(original, "ACCEPT", null, "reviewer")))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void concurrentSubmissionsRecordExactlyOneDecision() throws Exception {
        var decisions = new BenchmarkRecommendationDecision(jdbc);
        UUID first = insertRecommendation(1, "reference@1");
        UUID second = insertRecommendation(2, "candidate@2");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures = List.of(first, second).stream().map(id -> executor.submit(() -> {
                ready.countDown();
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                try {
                    transaction.execute(ignored -> decisions.decide(id, "ACCEPT", null, "reviewer"));
                    return true;
                } catch (ConflictException expected) {
                    return false;
                }
            })).toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int accepted = 0;
            for (var future : futures) if (future.get(10, TimeUnit.SECONDS)) accepted++;
            assertThat(accepted).isOne();
        }
        assertThat(reports().get(runId).decisions()).hasSize(1);
    }

    @Test
    void deferredChoiceCannotConsumeTheOnlyDecision() {
        var decisions = new BenchmarkRecommendationDecision(jdbc);
        UUID recommendation = insertRecommendation(1, "reference@1");
        assertThatThrownBy(() -> transaction.execute(ignored -> decisions.decide(recommendation, "DEFER", null, "reviewer")))
                .isInstanceOf(ValidationException.class);
        assertThat(reports().get(runId).decisions()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"RECOMMEND", "NOT_RECOMMEND"})
    void explicitCandidateDecisionDoesNotRequireSystemWinner(String choice) {
        var decisions = new BenchmarkRecommendationDecision(jdbc);
        UUID original = insertRecommendation(1, null);
        var saved = transaction.execute(ignored -> decisions.decide(original, choice, "Reviewed tie", "reviewer"));
        UUID next = insertRecommendation(2, "candidate@2");
        var recorded = reports().get(runId).decisions();
        assertThat(recorded).hasSize(1);
        assertThat(recorded.getFirst().id()).isEqualTo(saved.id());
        assertThat(recorded.getFirst().decision()).isEqualTo(choice);
        assertThat(recorded.getFirst().recommendedFlow()).isNull();
        assertThatThrownBy(() -> transaction.execute(ignored -> decisions.decide(next, "RECOMMEND", null, "reviewer")))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void usesLatestComparisonAndDoesNotReuseRecommendationWhenLatestHasNone() {
        jdbc.update("UPDATE benchmark_runs SET challenger_flow='candidate@2' WHERE id=?", runId);
        UUID benchmarkId = jdbc.queryForObject("SELECT benchmark_id FROM benchmark_runs WHERE id=?", UUID.class, runId);
        var definitions = new BenchmarkDefinitionService(jdbc, json, null, null);
        var empty = definitions.verdictsForBenchmark(benchmarkId).get(runId);
        assertThat(empty.systemRecommendation()).isNull();
        assertThat(empty.userDecision()).isNull();
        insertRecommendation(1, "candidate@2");
        assertThat(definitions.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation()).isEqualTo("RECOMMEND");
        insertRecommendation(2, "reference@1");
        assertThat(definitions.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation()).isEqualTo("NOT_RECOMMEND");
        insertRecommendation(3, null);
        assertThat(definitions.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation()).isEqualTo("INCONCLUSIVE");
        jdbc.update("""
                INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id,version_no,schema_hash,evaluation_ids_json,summary_json,created_at)
                VALUES (?, ?, 4, 'schema','[]','{}',clock_timestamp())
                """, UUID.randomUUID(), runId);
        assertThat(definitions.verdictsForBenchmark(benchmarkId).get(runId).systemRecommendation()).isNull();
        assertThat(definitions.verdictsForBenchmark(UUID.randomUUID())).isEmpty();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(value = {
            "ACCEPT,candidate@2,RECOMMEND", "REJECT,candidate@2,NOT_RECOMMEND",
            "ACCEPT,reference@1,NOT_RECOMMEND", "REJECT,reference@1,RECOMMEND",
            "DEFER,candidate@2,DEFER", "ACCEPT,NULL,DEFER", "RECOMMEND,NULL,RECOMMEND", "NOT_RECOMMEND,NULL,NOT_RECOMMEND"
    }, nullValues = "NULL")
    void userDecisionKeepsItsMeaningAfterNewRecommendation(String decision, String flow, String expected) {
        jdbc.update("UPDATE benchmark_runs SET challenger_flow='candidate@2' WHERE id=?", runId);
        UUID benchmarkId = jdbc.queryForObject("SELECT benchmark_id FROM benchmark_runs WHERE id=?", UUID.class, runId);
        UUID original = insertRecommendation(1, flow);
        // Read compatible historical decision values as they are stored; current command admission is tested separately.
        jdbc.update("""
                INSERT INTO benchmark_user_decisions(id,recommendation_id,decision,comment,decided_by,decided_at)
                VALUES (?,?,?,'test','actor',clock_timestamp())
                """, UUID.randomUUID(), original, decision);
        insertRecommendation(2, "candidate@2");
        var definitions = new BenchmarkDefinitionService(jdbc, json, null, null);
        var verdict = definitions.verdictsForBenchmark(benchmarkId).get(runId);
        assertThat(verdict.systemRecommendation()).isEqualTo("RECOMMEND");
        assertThat(verdict.userDecision()).isEqualTo(expected);
    }

    private void compare() {
        transaction.executeWithoutResult(ignored -> reports().compareIfChanged(runId));
    }

    private BenchmarkReportPublication.PublicationSummary publish() {
        return reports().publishFenced(operation -> transaction.execute(ignored -> operation.getAsBoolean()));
    }

    private long resourceVersion() {
        return jdbc.queryForObject("SELECT resource_version FROM benchmark_runs WHERE id=?", Long.class, runId);
    }

    private Long checkedVersion() {
        return jdbc.queryForObject("SELECT report_checked_resource_version FROM benchmark_runs WHERE id=?", Long.class, runId);
    }

    private void finishRetry(Runnable attempts) {
        transaction.executeWithoutResult(ignored -> {
            jdbc.update("""
                    UPDATE benchmark_runs SET status='RUNNING', finished_at=NULL, resource_version=resource_version+1 WHERE id=?
                    """, runId);
            attempts.run();
            BenchmarkRunCompletion.finishParentIfTerminal(jdbc, runId);
        });
    }

    private UUID recommendation() {
        return jdbc.queryForObject("SELECT id FROM benchmark_recommendations WHERE benchmark_run_id=? ORDER BY created_at DESC LIMIT 1",
                UUID.class, runId);
    }

    private UUID caseFor(UUID evaluation) {
        return jdbc.queryForObject("SELECT run_case_id FROM benchmark_evaluations WHERE id=?", UUID.class, evaluation);
    }

    private void setScore(UUID evaluation, int score) {
        jdbc.update("UPDATE benchmark_evaluations SET challenger_result_json=? WHERE id=?", metrics(score), evaluation);
    }

    private void addAttempt(UUID evaluation, int attempt, String status, String schema, int score) {
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,
                    model,instruction_hash,skills_json,subagents_json,reference_result_json,challenger_result_json,created_at)
                SELECT ?,run_case_id,judge_config_id,?,?,?,model,instruction_hash,skills_json,subagents_json,?, ?,clock_timestamp()
                FROM benchmark_evaluations WHERE id=?
                """, UUID.randomUUID(), attempt, status, schema, metrics(70), metrics(score), evaluation);
        jdbc.update("UPDATE benchmark_run_cases SET status=? WHERE id=?", "VALID".equals(status) ? "EVALUATED" : "EVALUATION_FAILED", caseFor(evaluation));
    }

    private static String metrics(int score) {
        return """
                {"completeness":%d,"correctness":%d,"test_coverage":%d,"critical_vulnerabilities":0,"critical_errors":0,"verdict":"PASS"}
                """.formatted(score, score, score);
    }

    private UUID insertRecommendation(int version, String flow) {
        UUID snapshot = UUID.randomUUID(), recommendation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id,version_no,schema_hash,evaluation_ids_json,summary_json,created_at)
                VALUES (?,?,?,'schema','[]','{}',clock_timestamp())
                """, snapshot, runId, version);
        jdbc.update("""
                INSERT INTO benchmark_recommendations(id,benchmark_run_id,comparison_snapshot_id,recommended_flow,reason,created_at)
                VALUES (?,?,?,?,'test',clock_timestamp())
                """, recommendation, runId, snapshot, flow);
        return recommendation;
    }

    private BenchmarkReportPublication reports() {
        return new BenchmarkReportPublication(jdbc, json, new BenchmarkRunQueries(jdbc, json),
                new BenchmarkJudgeDefaults(json));
    }
}
