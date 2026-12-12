package ru.hgd.sdlc.runtime;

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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class WorkerCleanupPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;

    private final UUID projectId = UUID.randomUUID();

    @BeforeAll
    static void migrate() throws Exception {
        var dataSource = new DriverManagerDataSource(
                DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        migrate(dataSource, "-cutover", "worker-v2-cutover");
        migrate(dataSource, "", "worker-v2-schema");
    }

    private static void migrate(DriverManagerDataSource dataSource, String suffix, String context) throws Exception {
        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:db/changelog/db.changelog-worker-execution-v2" + suffix + ".yaml");
        liquibase.setContexts(context);
        liquibase.afterPropertiesSet();
    }

    @BeforeEach
    void insertProject() {
        var teamId = UUID.randomUUID();
        var providerId = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Cleanup team " + teamId);
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())
                """, providerId, "Cleanup SCM " + providerId);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Cleanup project " + projectId, teamId, providerId);
    }

    @Test
    void runCleanupJobCommitsWithMetadataDeletionAndKeepsTheOriginalPathOnRetry() {
        String ownerRoot = "/disposable/run-owner";
        String owner = insertWorker(ownerRoot, "UNREACHABLE");
        UUID runId = UUID.randomUUID();
        String runPath = ownerRoot + "/previous-layout/" + runId;
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}','COMPLETED','done','test','actor',now(),?,
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?)
                """, runId, projectId, "cleanup-" + runId, runPath, owner);
        var expected = new CleanupJob(owner, "RUN", runId.toString(), runPath);

        transaction.executeWithoutResult(status -> {
            enqueueAndDeleteRun(runId);
            assertThat(pendingFor(owner)).containsExactly(expected);
            assertThat(runExists(runId)).isFalse();
            status.setRollbackOnly();
        });

        assertThat(pendingFor(owner)).isEmpty();
        assertThat(runExists(runId)).isTrue();

        transaction.executeWithoutResult(status -> enqueueAndDeleteRun(runId));

        assertThat(runExists(runId)).isFalse();
        assertThat(pendingFor(owner)).containsExactly(expected);
        retryWithDifferentPath(expected);
        assertThat(pendingFor(owner)).containsExactly(expected);
    }

    @Test
    void evidenceCleanupJobsCommitWithCaseDeletionAndRemainSeparateByOwner() {
        String firstRoot = "/disposable/evidence-owner-a";
        String secondRoot = "/disposable/evidence-owner-b";
        String firstOwner = insertWorker(firstRoot, "DRAINING");
        String secondOwner = insertWorker(secondRoot, "UNREACHABLE");
        UUID benchmarkRunId = insertBenchmarkRun();
        UUID firstCase = insertCase(benchmarkRunId, 2, firstOwner);
        UUID secondCase = insertCase(benchmarkRunId, 7, secondOwner);
        var first = new CleanupJob(firstOwner, "BENCHMARK_EVIDENCE", benchmarkRunId + "/" + firstCase + "/2",
                firstRoot + "/benchmark-evidence/" + benchmarkRunId + "/case-2");
        var second = new CleanupJob(secondOwner, "BENCHMARK_EVIDENCE", benchmarkRunId + "/" + secondCase + "/7",
                secondRoot + "/benchmark-evidence/" + benchmarkRunId + "/case-7");
        jdbc.update("""
                INSERT INTO benchmark_case_evidence(id,run_case_id,root_path,manifest_json,manifest_sha256,created_at)
                VALUES (?,?,?,'{}',repeat('a',64),now())
                """, UUID.randomUUID(), firstCase, first.path());

        transaction.executeWithoutResult(status -> {
            enqueueAndDeleteBenchmarkRun(benchmarkRunId);
            assertThat(pendingFor(firstOwner)).containsExactly(first);
            assertThat(pendingFor(secondOwner)).containsExactly(second);
            assertThat(caseIds(benchmarkRunId)).isEmpty();
            assertThat(evidencePaths(firstCase)).isEmpty();
            status.setRollbackOnly();
        });

        assertThat(pendingFor(firstOwner)).isEmpty();
        assertThat(pendingFor(secondOwner)).isEmpty();
        assertThat(caseIds(benchmarkRunId)).containsExactlyInAnyOrder(firstCase, secondCase);
        assertThat(evidencePaths(firstCase)).containsExactly(first.path());

        transaction.executeWithoutResult(status -> enqueueAndDeleteBenchmarkRun(benchmarkRunId));

        assertThat(caseIds(benchmarkRunId)).isEmpty();
        assertThat(evidencePaths(firstCase)).isEmpty();
        assertThat(pendingFor(firstOwner)).containsExactly(first);
        assertThat(pendingFor(secondOwner)).containsExactly(second);
        retryWithDifferentPath(first);
        retryWithDifferentPath(second);
        assertThat(pendingFor(firstOwner)).containsExactly(first);
        assertThat(pendingFor(secondOwner)).containsExactly(second);
    }

    @Test
    void conversationCleanupRollsBackWithSoftDeleteAndKeepsRunWithSameKey() {
        String ownerRoot = "/disposable/conversation-owner";
        String owner = insertWorker(ownerRoot, "DRAINING");
        UUID conversationId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,created_at) VALUES (?,?,?,now())
                """, userId, "cleanup-" + userId, "Cleanup user");
        jdbc.update("""
                INSERT INTO assistant_conversations(id,owner_user_id,worker_id,created_at,updated_at)
                VALUES (?,?,?,now(),now())
                """, conversationId, userId, owner);
        String key = conversationId.toString();
        String conversationPath = ownerRoot + "/conversation/" + key;
        var pendingRun = new CleanupJob(owner, "RUN", key, ownerRoot + "/" + key);
        var pendingConversation = new CleanupJob(owner, "ASSISTANT_CONVERSATION", key, conversationPath);
        enqueue(pendingRun);

        transaction.executeWithoutResult(status -> {
            softDeleteAndEnqueueConversation(conversationId, conversationPath);
            assertThat(conversationDeleted(conversationId)).isTrue();
            assertThat(pendingFor(owner)).containsExactlyInAnyOrder(pendingRun, pendingConversation);
            status.setRollbackOnly();
        });

        assertThat(conversationDeleted(conversationId)).isFalse();
        assertThat(pendingFor(owner)).containsExactly(pendingRun);

        transaction.executeWithoutResult(status -> softDeleteAndEnqueueConversation(conversationId, conversationPath));

        assertThat(conversationDeleted(conversationId)).isTrue();
        retryWithDifferentPath(pendingConversation);
        assertThat(pendingFor(owner)).containsExactlyInAnyOrder(pendingRun, pendingConversation);
    }

    // Test fixtures exercise the DB2 queue with the metadata mutations in the same PostgreSQL transaction.
    private void enqueueAndDeleteRun(UUID runId) {
        CleanupJob job = jdbc.queryForObject("""
                SELECT worker_id, 'RUN', CAST(id AS text), workspace_root FROM runs WHERE id=?
                """, (row, index) -> new CleanupJob(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4)), runId);
        enqueue(job);
        jdbc.update("DELETE FROM runs WHERE id=?", runId);
    }

    private void enqueueAndDeleteBenchmarkRun(UUID runId) {
        List<CleanupJob> jobs = jdbc.query("""
                SELECT c.worker_id, 'BENCHMARK_EVIDENCE', concat(c.benchmark_run_id, '/', c.id, '/', c.ordinal),
                    concat(w.workspace_root, '/benchmark-evidence/', c.benchmark_run_id, '/case-', c.ordinal)
                FROM benchmark_run_cases c JOIN run_workers w ON w.worker_id=c.worker_id
                WHERE c.benchmark_run_id=?
                """, (row, index) -> new CleanupJob(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4)), runId);
        jobs.forEach(this::enqueue);
        jdbc.update("DELETE FROM benchmark_runs WHERE id=?", runId);
    }

    private void softDeleteAndEnqueueConversation(UUID conversationId, String path) {
        String owner = jdbc.queryForObject("""
                UPDATE assistant_conversations SET deleted_at=now() WHERE id=? AND deleted_at IS NULL
                RETURNING worker_id
                """, String.class, conversationId);
        enqueue(new CleanupJob(owner, "ASSISTANT_CONVERSATION", conversationId.toString(), path));
    }

    private boolean conversationDeleted(UUID conversationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT deleted_at IS NOT NULL FROM assistant_conversations WHERE id=?
                """, Boolean.class, conversationId));
    }

    private void enqueue(CleanupJob job) {
        jdbc.update("""
                INSERT INTO workspace_cleanup_jobs(worker_id,target_kind,target_key,path) VALUES (?,?,?,?)
                ON CONFLICT (worker_id,target_kind,target_key) DO NOTHING
                """, job.workerId(), job.kind(), job.key(), job.path());
    }

    private void retryWithDifferentPath(CleanupJob job) {
        enqueue(new CleanupJob(job.workerId(), job.kind(), job.key(), job.path() + "-changed"));
    }

    private List<CleanupJob> pendingFor(String owner) {
        return jdbc.query("""
                SELECT worker_id,target_kind,target_key,path FROM workspace_cleanup_jobs WHERE worker_id=?
                """, (row, index) -> new CleanupJob(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4)), owner);
    }

    private boolean runExists(UUID runId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM runs WHERE id=?)", Boolean.class, runId));
    }

    private List<UUID> caseIds(UUID benchmarkRunId) {
        return jdbc.queryForList("SELECT id FROM benchmark_run_cases WHERE benchmark_run_id=?",
                UUID.class, benchmarkRunId);
    }

    private List<String> evidencePaths(UUID caseId) {
        return jdbc.queryForList("SELECT root_path FROM benchmark_case_evidence WHERE run_case_id=?",
                String.class, caseId);
    }

    private String insertWorker(String root, String state) {
        String workerId = "cleanup-test-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid',?,now(),0,?,'local')
                """, workerId, UUID.randomUUID(), state, root);
        return workerId;
    }

    private UUID insertBenchmarkRun() {
        UUID basketId = UUID.randomUUID();
        UUID benchmarkId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,
                    created_by,created_at,updated_at)
                VALUES (?,?,'test@1','[]','actor',now(),now())
                """, basketId, projectId);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','actor',now(),now())
                """, benchmarkId, projectId, basketId);
        jdbc.update("""
                INSERT INTO benchmark_runs(id,project_id,benchmark_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                VALUES (?,?,?,'test@1','test@2','FINAL','AUTOMATIC','COMPLETED','{}','actor',now())
                """, runId, projectId, benchmarkId);
        return runId;
    }

    private UUID insertCase(UUID benchmarkRunId, int ordinal, String workerId) {
        UUID caseId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                    feature_request,status,availability_status,worker_id)
                VALUES (?,?,?,?,'{}','test','EVALUATED','UNAVAILABLE',?)
                """, caseId, benchmarkRunId, ordinal, UUID.randomUUID(), workerId);
        return caseId;
    }

    private record CleanupJob(String workerId, String kind, String key, String path) {}
}
