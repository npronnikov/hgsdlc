package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.benchmark.BenchmarkDeletionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalEvidenceCleanup;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.test.worker-fixture=v2",
        "hgsdlc.worker.execution-profile-key=cleanup-test"
})
class OwnedCleanupAdmissionPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        for (String target : List.of("worker-v2-cutover", "worker-v2-schema")) {
            HgdSdlcApplication.main(new String[] {
                    "--hgsdlc.schema-migrate-only=true", "--hgsdlc.schema-target=" + target,
                    "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                    "--spring.datasource.username=" + DATABASE.getUsername(),
                    "--spring.datasource.password=" + DATABASE.getPassword()
            });
        }
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RunCleanupService cleanup;
    @Autowired BenchmarkDeletionService deletion;
    @MockBean BenchmarkLocalEvidenceCleanup localEvidenceCleanup;
    @TempDir Path temp;
    private final UUID projectId = UUID.randomUUID();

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
    void purgeExcludesPinsAndCommitsOnlyTheOwnerQueueAndMetadata() throws Exception {
        Path ownerRoot = temp.resolve("run-owner");
        String owner = insertWorker(ownerRoot.toString(), "UNREACHABLE");
        UUID runId = UUID.randomUUID();
        UUID pinned = UUID.randomUUID();
        UUID restoring = UUID.randomUUID();
        UUID benchmarkProtected = UUID.randomUUID();
        Path runPath = Files.createDirectories(ownerRoot.resolve("runs").resolve(runId.toString()));
        Path marker = Files.writeString(runPath.resolve("owner-only.txt"), "keep until worker cleanup");
        insertRun(runId, owner, runPath);
        insertRun(pinned, owner, ownerRoot.resolve("runs").resolve(pinned.toString()));
        insertRun(restoring, owner, ownerRoot.resolve("runs").resolve(restoring.toString()));
        insertRun(benchmarkProtected, owner, ownerRoot.resolve("runs").resolve(benchmarkProtected.toString()));
        jdbc.update("UPDATE runs SET benchmark_protected=true WHERE id=?", benchmarkProtected);
        jdbc.update("""
                INSERT INTO failure_snapshot_operations(id,run_id,request_key,branch_name,requested_by,status,
                    repository_states_json,created_at,updated_at)
                VALUES (?,?,'pin','snapshot','operator','PENDING','{}',now(),now())
                """, UUID.randomUUID(), pinned);
        jdbc.update("""
                INSERT INTO debug_continuations(id,run_id,request_key,checkpoint_node_execution_id,
                    draft_resource_version,frozen_payload_json,status,created_at,updated_at)
                VALUES (?,?,'restore',?,0,'{}','RESTORING',now(),now())
                """, UUID.randomUUID(), restoring, UUID.randomUUID());

        var before = Instant.parse("2026-01-02T00:00:00Z");
        var preview = cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(before, true, "operator"));
        assertThat(preview.candidateRunCount()).isEqualTo(1);
        assertThat(preview.workspaceDirectoryCount()).isEqualTo(1);
        assertThat(preview.protectedRunCount()).isEqualTo(1);
        assertThat(pendingFor(owner)).isEmpty();

        var command = new PurgeRunsBeforeCommand(before, false, "operator");
        var job = new CleanupJob(owner, "RUN", runId.toString(), runPath.toString());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            cleanup.purgeRunsBefore(command);
            assertThat(pendingFor(owner)).containsExactly(job);
            status.setRollbackOnly();
        });
        assertThat(runExists(runId)).isTrue();
        assertThat(pendingFor(owner)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_purge_audit WHERE actor='operator'", Integer.class))
                .isZero();

        assertThat(cleanup.purgeRunsBefore(command)).isEqualTo(preview);
        assertThat(pendingFor(owner)).containsExactly(job);
        assertThat(runExists(runId)).isFalse();
        assertThat(runExists(pinned)).isTrue();
        assertThat(runExists(restoring)).isTrue();
        assertThat(runExists(benchmarkProtected)).isTrue();
        assertThat(marker).exists();
    }

    @Test
    void deletingBenchmarkQueuesOnlyTheExactCasePathsAndRollsBackTogether() {
        String firstRoot = temp.resolve("first").toString();
        String secondRoot = temp.resolve("second").toString();
        String firstOwner = insertWorker(firstRoot, "DRAINING");
        String secondOwner = insertWorker(secondRoot, "UNREACHABLE");
        UUID runId = insertBenchmarkRun();
        UUID firstCase = insertCase(runId, 2, firstOwner);
        UUID secondCase = insertCase(runId, 7, secondOwner);
        var first = new CleanupJob(firstOwner, "BENCHMARK_EVIDENCE", runId + "/" + firstCase + "/2",
                firstRoot + "/benchmark-evidence/" + runId + "/case-2");
        var second = new CleanupJob(secondOwner, "BENCHMARK_EVIDENCE", runId + "/" + secondCase + "/7",
                secondRoot + "/benchmark-evidence/" + runId + "/case-7");
        jdbc.update("""
                INSERT INTO benchmark_case_evidence(id,run_case_id,root_path,manifest_json,manifest_sha256,created_at)
                VALUES (?,?,?,'{}',repeat('a',64),now())
                """, UUID.randomUUID(), firstCase, first.path());
        UUID benchmarkId = jdbc.queryForObject("SELECT benchmark_id FROM benchmark_runs WHERE id=?", UUID.class, runId);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            deletion.deleteRun(runId);
            assertThat(pendingFor(firstOwner)).containsExactly(first);
            assertThat(pendingFor(secondOwner)).containsExactly(second);
            status.setRollbackOnly();
        });
        assertThat(caseIds(runId)).containsExactlyInAnyOrder(firstCase, secondCase);
        assertThat(pendingFor(firstOwner)).isEmpty();
        assertThat(pendingFor(secondOwner)).isEmpty();

        jdbc.update("UPDATE benchmark_case_evidence SET root_path=? WHERE run_case_id=?", second.path(), firstCase);
        assertThatThrownBy(() -> deletion.deleteBenchmark(benchmarkId)).isInstanceOf(ConflictException.class);
        assertThat(caseIds(runId)).containsExactlyInAnyOrder(firstCase, secondCase);
        assertThat(pendingFor(firstOwner)).isEmpty();
        jdbc.update("UPDATE benchmark_case_evidence SET root_path=? WHERE run_case_id=?", first.path(), firstCase);

        deletion.deleteBenchmark(benchmarkId);
        assertThat(caseIds(runId)).isEmpty();
        assertThat(pendingFor(firstOwner)).containsExactly(first);
        assertThat(pendingFor(secondOwner)).containsExactly(second);
        verifyNoInteractions(localEvidenceCleanup);
    }

    private void insertRun(UUID runId, String workerId, Path path) {
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}','COMPLETED','done','test','actor',
                    '2026-01-01T00:00:00Z',?,'REQUIRE_ALL_GATES','RUN_CONSOLE',?,?)
                """, runId, projectId, "cleanup-" + runId, path.toString(), workerId);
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
