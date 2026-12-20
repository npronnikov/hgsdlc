package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.benchmark.BenchmarkDeletionService;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles("test")
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false",
        "hgsdlc.worker.execution-profile-key=cleanup-test"
})
class OwnedCleanupAdmissionPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RunCleanupService cleanup;
    @Autowired RunCleanupTxService cleanupTransactions;
    @Autowired BenchmarkDeletionService deletion;
    @TempDir Path temp;
    private final UUID projectId = UUID.randomUUID();

    @BeforeEach
    void insertProject() {
        // The disposable database must not contribute candidates or owner jobs from a prior scenario.
        jdbc.execute("TRUNCATE runs, workspace_cleanup_jobs, run_purge_audit CASCADE");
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void purgeExcludesPinsAndCommitsOnlyTheOwnerQueueAndMetadata(boolean automatic) throws Exception {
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

        if (automatic) {
            assertThat(cleanup.purgeExpired(before, UUID.randomUUID(), runner()))
                    .isEqualTo(new RunPurgeUseCase.AgePurgeResult(1, 0, 0, false));
        } else {
            assertThat(cleanup.purgeRunsBefore(command)).isEqualTo(preview);
        }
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
    }

    @Test
    void deleteCompletedBenchmarkRunRemovesReportAndEvidenceAndKeepsWorkflowRuns() throws Exception {
        Path ownerRoot = temp.resolve("completed-owner");
        String owner = insertWorker(ownerRoot.toString(), "UNREACHABLE");
        UUID runId = insertBenchmarkRun();
        UUID benchmarkId = jdbc.queryForObject("SELECT benchmark_id FROM benchmark_runs WHERE id=?", UUID.class, runId);
        UUID basketId = jdbc.queryForObject("SELECT basket_id FROM benchmarks WHERE id=?", UUID.class, benchmarkId);
        UUID workflowRun = UUID.randomUUID();
        insertRun(workflowRun, owner, ownerRoot.resolve("runs").resolve(workflowRun.toString()));
        UUID caseId = insertCase(runId, 1, owner);
        jdbc.update("UPDATE benchmark_run_cases SET source_run_id=?,candidate_run_id=? WHERE id=?",
                workflowRun, workflowRun, caseId);
        Path caseRoot = ownerRoot.resolve("benchmark-evidence").resolve(runId.toString()).resolve("case-1");
        Files.createDirectories(caseRoot);
        var marker = Files.writeString(caseRoot.resolve("evidence.txt"), "owner evidence");
        UUID evidence = UUID.randomUUID(), metrics = UUID.randomUUID(), evaluation = UUID.randomUUID();
        UUID judge = UUID.randomUUID(), snapshot = UUID.randomUUID(), recommendation = UUID.randomUUID(), decision = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_case_evidence(id,run_case_id,root_path,manifest_json,manifest_sha256,created_at)
                VALUES (?,?,?,'{}',repeat('a',64),now())
                """, evidence, caseId, caseRoot.toString());
        jdbc.update("INSERT INTO benchmark_process_metrics(id,run_case_id,metrics_json,computed_at) VALUES (?,?,'{}',now())",
                metrics, caseId);
        jdbc.update("""
                INSERT INTO benchmark_judge_configs(id,benchmark_run_id,name,model,instruction,skills_json,subagents_json,
                    schema_json,schema_hash,created_at) VALUES (?,?,'judge','model','instruction','[]','[]','{}','hash',now())
                """, judge, runId);
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judge, runId);
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,
                    model,instruction_hash,skills_json,subagents_json,created_at)
                VALUES (?,?,?,1,'VALID','hash','model','hash','[]','[]',now())
                """, evaluation, caseId, judge);
        jdbc.update("""
                INSERT INTO benchmark_comparison_snapshots(id,benchmark_run_id,version_no,schema_hash,evaluation_ids_json,summary_json,created_at)
                VALUES (?,?,1,'hash','[]','{}',now())
                """, snapshot, runId);
        jdbc.update("""
                INSERT INTO benchmark_recommendations(id,benchmark_run_id,comparison_snapshot_id,recommended_flow,reason,created_at)
                VALUES (?,?,?,'test@2','better',now())
                """, recommendation, runId, snapshot);
        jdbc.update("""
                INSERT INTO benchmark_user_decisions(id,recommendation_id,decision,decided_by,decided_at)
                VALUES (?,?,'RECOMMEND','actor',now())
                """, decision, recommendation);

        var job = new CleanupJob(owner, "BENCHMARK_EVIDENCE", runId + "/" + caseId + "/1", caseRoot.toString());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            deletion.deleteRun(runId);
            assertThat(pendingFor(owner)).containsExactly(job);
            assertThat(marker).exists();
        });
        for (var entry : Map.of("benchmark_runs", runId, "benchmark_run_cases", caseId,
                "benchmark_case_evidence", evidence, "benchmark_process_metrics", metrics,
                "benchmark_evaluations", evaluation, "benchmark_judge_configs", judge,
                "benchmark_comparison_snapshots", snapshot, "benchmark_recommendations", recommendation,
                "benchmark_user_decisions", decision).entrySet()) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + entry.getKey() + " WHERE id=?",
                    Integer.class, entry.getValue())).as(entry.getKey()).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmarks WHERE id=?", Integer.class, benchmarkId)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_baskets WHERE id=?", Integer.class, basketId)).isOne();
        assertThat(runExists(workflowRun)).isTrue();
        assertThat(pendingFor(owner)).containsExactly(job);
        assertThat(marker).exists();
    }

    @Test
    void activeBenchmarkRunBlocksDeletionOfRunAndDefinition() {
        String owner = insertWorker(temp.resolve("active-owner").toString(), "READY");
        UUID runId = insertBenchmarkRun();
        UUID benchmarkId = jdbc.queryForObject("SELECT benchmark_id FROM benchmark_runs WHERE id=?", UUID.class, runId);
        UUID caseId = insertCase(runId, 1, owner);
        jdbc.update("UPDATE benchmark_runs SET status='RUNNING' WHERE id=?", runId);
        assertThatThrownBy(() -> deletion.deleteRun(runId)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> deletion.deleteBenchmark(benchmarkId)).isInstanceOf(ConflictException.class);
        assertThat(caseIds(runId)).containsExactly(caseId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_runs WHERE id=?", Integer.class, runId)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmarks WHERE id=?", Integer.class, benchmarkId)).isOne();
        assertThat(pendingFor(owner)).isEmpty();
    }

    @Test
    void deletingBenchmarkDeletesEveryRunButKeepsBasketAndQueuesBothOwners() {
        String firstRoot = temp.resolve("first-owner").toString();
        String secondRoot = temp.resolve("second-owner").toString();
        String firstOwner = insertWorker(firstRoot, "DRAINING");
        String secondOwner = insertWorker(secondRoot, "UNREACHABLE");
        UUID first = insertBenchmarkRun();
        UUID benchmarkId = jdbc.queryForObject("SELECT benchmark_id FROM benchmark_runs WHERE id=?", UUID.class, first);
        UUID basketId = jdbc.queryForObject("SELECT basket_id FROM benchmarks WHERE id=?", UUID.class, benchmarkId);
        UUID second = insertBenchmarkRun(benchmarkId, "DRAFT");
        UUID firstCase = insertCase(first, 1, firstOwner);
        UUID secondCase = insertCase(second, 2, secondOwner);
        deletion.deleteBenchmark(benchmarkId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmarks WHERE id=?", Integer.class, benchmarkId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_runs WHERE id IN (?,?)", Integer.class, first, second)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM benchmark_baskets WHERE id=?", Integer.class, basketId)).isOne();
        assertThat(caseIds(first)).isEmpty();
        assertThat(caseIds(second)).isEmpty();
        assertThat(pendingFor(firstOwner)).containsExactly(new CleanupJob(firstOwner, "BENCHMARK_EVIDENCE",
                first + "/" + firstCase + "/1", firstRoot + "/benchmark-evidence/" + first + "/case-1"));
        assertThat(pendingFor(secondOwner)).containsExactly(new CleanupJob(secondOwner, "BENCHMARK_EVIDENCE",
                second + "/" + secondCase + "/2", secondRoot + "/benchmark-evidence/" + second + "/case-2"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void purgeDeletesRunGraphAndFinalizesRetiredAdapter(boolean automatic) throws Exception {
        Path ownerRoot = temp.resolve("graph-owner");
        String owner = insertWorker(ownerRoot.toString(), "UNREACHABLE");
        UUID runId = UUID.randomUUID();
        Path runPath = Files.createDirectories(ownerRoot.resolve("runs").resolve(runId.toString()));
        Path marker = Files.writeString(runPath.resolve("owner-only.txt"), "keep until worker cleanup");
        insertRun(runId, owner, runPath);
        jdbc.update("UPDATE runs SET status='CRASHED' WHERE id=?", runId);

        UUID reviewAttempt = insertAttempt(runId, "review", "human_approval");
        UUID externalAttempt = insertAttempt(runId, "external", "external_gate");
        UUID gateId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,assignee_role,payload_json,opened_at,closed_at)
                VALUES (?,?,?,'review','HUMAN_APPROVAL','APPROVED','TEAM_MEMBER','{"human_approval_contract":"role_review_v1"}',now(),now())
                """, gateId, runId, reviewAttempt);
        jdbc.update("""
                INSERT INTO audit_events(id,run_id,node_execution_id,gate_id,sequence_no,event_type,event_time,actor_type,actor_id)
                VALUES (?,?,?,?,1,'gate_approved',now(),'SYSTEM','runtime')
                """, UUID.randomUUID(), runId, reviewAttempt, gateId);
        jdbc.update("""
                INSERT INTO artifact_versions(id,run_id,node_id,node_execution_id,identity_key,artifact_key,path,scope,kind,created_at)
                VALUES (?,?,'review',?,?,'report','report.md','RUN','PRODUCED',now())
                """, UUID.randomUUID(), runId, reviewAttempt, reviewAttempt.toString());
        jdbc.update("""
                INSERT INTO run_repositories(id,run_id,alias,repo_url,target_branch,work_branch,created_at,updated_at)
                VALUES (?,?,'main','file:///unused','main','work',now(),now())
                """, UUID.randomUUID(), runId);

        jdbc.update("""
                INSERT INTO run_input_files(run_id,source_id,file_no,file_name,content)
                VALUES (?,?,0,'request.txt',?)
                """, runId, runId, new byte[]{1, 2, 3});
        UUID hook = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO outbound_hook(id,project_id,name,display_name,url,method,event,created_at)
                VALUES (?,?,'retention','Retention','https://example.test','POST','run_completed',now())
                """, hook, projectId);
        jdbc.update("""
                INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at)
                VALUES (?,?,?,'run_completed','{}',now(),now())
                """, UUID.randomUUID(), runId, hook);
        jdbc.update("""
                INSERT INTO run_workspace_cleanup_log(id,run_id,cleaned_at,run_status,size_bytes,reason,triggered_by,worker_id)
                VALUES (?,?,now(),'COMPLETED',123,'AGE','system',?)
                """, UUID.randomUUID(), runId, owner);

        UUID user = UUID.randomUUID();
        UUID conversation = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,username,display_name,created_at) VALUES (?,?,'Cleanup test',now())",
                user, "purge-chat-" + user);
        jdbc.update("""
                INSERT INTO assistant_conversations(id,owner_user_id,conversation_kind,created_at,updated_at,worker_id,bound_run_id)
                VALUES (?,?,'GATE',now(),now(),?,?)
                """, conversation, user, owner, runId);
        jdbc.update("INSERT INTO gate_conversation_link(gate_id,conversation_id,created_at) VALUES (?,?,now())",
                gateId, conversation);
        jdbc.update("INSERT INTO assistant_chat_messages(id,conversation_id,role,content,created_at) VALUES (?,?,'agent','history',now())",
                UUID.randomUUID(), conversation);

        String adapterId = "jenkins@" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO external_adapter_config(id,project_id,provider_type,display_name,config_yaml,config_sha256,
                    secret_ref,status,created_at,updated_at,deleted_at,secret_deleted_at)
                VALUES (?,?,'jenkins','Retired','connection: {}','sha','retired-secret','DISABLED',now(),now(),now(),now())
                """, adapterId, projectId);
        UUID binding = UUID.randomUUID();
        UUID external = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO run_external_gate_binding(id,run_id,node_id,adapter_id,config_yaml,config_sha256,binding_source,bound_at)
                VALUES (?,?,'external',?,'connection: {}','sha','USER_SELECTED',now())
                """, binding, runId, adapterId);
        jdbc.update("""
                INSERT INTO external_gate_execution(id,run_id,node_execution_id,node_id,binding_id,adapter_id,provider_type,
                    completion_mode,status,deadline_at,started_at,updated_at)
                VALUES (?,?,?,'external',?,?,'jenkins','POLLING','RESOLVED',now(),now(),now())
                """, external, runId, externalAttempt, binding, adapterId);
        jdbc.update("""
                INSERT INTO external_gate_exchange(id,execution_id,sequence_no,direction,exchange_type,request_method,request_url,created_at)
                VALUES (?,?,1,'OUTBOUND','poll','GET','https://example.test',now())
                """, UUID.randomUUID(), external);
        jdbc.update("INSERT INTO external_gate_callback(id,run_id,execution_id,status,created_at) VALUES (?,?,?,'success',now())",
                UUID.randomUUID(), runId, external);

        Instant before = Instant.parse("2026-01-02T00:00:00Z");
        var preview = cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(before, true, "operator"));
        assertThat(preview.candidateRunCount()).isOne();
        assertThat(preview.workspaceDirectoryCount()).isOne();
        assertThat(pendingFor(owner)).isEmpty();
        assertThat(runExists(runId)).isTrue();
        for (String table : List.of("node_executions", "gate_instances", "audit_events", "artifact_versions",
                "run_repositories", "run_input_files", "notification_deliveries", "run_external_gate_binding",
                "external_gate_execution", "external_gate_callback")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE run_id=?", Integer.class, runId))
                    .as(table).isPositive();
        }

        if (automatic) {
            assertThat(cleanup.purgeExpired(Instant.now().plusSeconds(10), UUID.randomUUID(), runner()))
                    .isEqualTo(new RunPurgeUseCase.AgePurgeResult(1, 0, 0, false));
        } else {
            assertThat(cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(before, false, "operator"))).isEqualTo(preview);
        }
        assertThat(runExists(runId)).isFalse();
        for (String table : List.of("node_executions", "gate_instances", "audit_events", "artifact_versions",
                "run_repositories", "run_input_files", "notification_deliveries", "run_external_gate_binding",
                "external_gate_execution", "external_gate_callback")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE run_id=?", Integer.class, runId))
                    .as(table).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_gate_exchange WHERE execution_id=?", Integer.class, external)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_adapter_config WHERE id=?", Integer.class, adapterId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM gate_conversation_link WHERE gate_id=?", Integer.class, gateId)).isZero();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM assistant_conversations WHERE id=?", Boolean.class, conversation)).isTrue();
        assertThat(jdbc.queryForObject("SELECT content FROM assistant_chat_messages WHERE conversation_id=?", String.class, conversation))
                .isEqualTo("history");
        assertThat(jdbc.queryForObject("SELECT worker_id FROM run_workspace_cleanup_log WHERE run_id=?", String.class, runId))
                .isEqualTo(owner);
        assertThat(pendingFor(owner)).containsExactlyInAnyOrder(
                new CleanupJob(owner, "RUN", runId.toString(), runPath.toString()),
                new CleanupJob(owner, "ASSISTANT_CONVERSATION", conversation.toString(),
                        ownerRoot.resolve("assistant").resolve(conversation.toString()).toString()));
        assertThat(marker).exists();
    }

    @Test
    void previewAndPurgeUseStoredPathEvenWhenDirectoryMissing() {
        Path root = temp.resolve("missing-owner");
        String owner = insertWorker(root.toString(), "UNREACHABLE");
        UUID runId = UUID.randomUUID();
        Path missing = root.resolve("runs").resolve(runId.toString());
        insertRun(runId, owner, missing);
        Instant before = Instant.parse("2026-01-02T00:00:00Z");

        var preview = cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(before, true, "operator"));
        assertThat(preview.candidateRunCount()).isOne();
        assertThat(preview.workspaceDirectoryCount()).isOne();
        assertThat(pendingFor(owner)).isEmpty();
        assertThat(runExists(runId)).isTrue();
        assertThat(missing).doesNotExist();

        assertThat(cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(before, false, "operator"))).isEqualTo(preview);
        assertThat(runExists(runId)).isFalse();
        assertThat(pendingFor(owner)).containsExactly(new CleanupJob(owner, "RUN", runId.toString(), missing.toString()));
        assertThat(missing).doesNotExist();
    }

    @Test
    void purgeKeepsActiveAndRecoverableCrashedRuns() throws Exception {
        Path root = temp.resolve("active-owner");
        String owner = insertWorker(root.toString(), "UNREACHABLE");
        UUID running = UUID.randomUUID();
        UUID crashed = UUID.randomUUID();
        Path runningPath = Files.createDirectories(root.resolve("runs").resolve(running.toString()));
        Path crashedPath = Files.createDirectories(root.resolve("runs").resolve(crashed.toString()));
        Path runningMarker = Files.writeString(runningPath.resolve("marker"), "active");
        Path crashedMarker = Files.writeString(crashedPath.resolve("marker"), "recoverable");
        insertRun(running, owner, runningPath);
        insertRun(crashed, owner, crashedPath);
        jdbc.update("UPDATE runs SET status='RUNNING' WHERE id=?", running);
        jdbc.update("UPDATE runs SET status='CRASHED' WHERE id=?", crashed);

        Instant cutoff = Instant.parse("2026-01-02T00:00:00Z");
        var preview = cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, true, "operator"));
        assertThat(preview.candidateRunCount()).isZero();
        assertThat(preview.workspaceDirectoryCount()).isZero();
        assertThat(cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, false, "operator"))).isEqualTo(preview);
        assertThat(runExists(running)).isTrue();
        assertThat(runExists(crashed)).isTrue();
        assertThat(pendingFor(owner)).isEmpty();
        assertThat(runningMarker).hasContent("active");
        assertThat(crashedMarker).hasContent("recoverable");
    }

    @Test
    void purgeRechecksExternalGateRetryReservationUnderRunLock() {
        Path root = temp.resolve("retry-owner");
        String owner = insertWorker(root.toString(), "UNREACHABLE");
        UUID runId = UUID.randomUUID();
        Path path = root.resolve("runs").resolve(runId.toString());
        insertRun(runId, owner, path);
        jdbc.update("UPDATE runs SET status='FAILED' WHERE id=?", runId);
        Instant cutoff = Instant.parse("2026-01-02T00:00:00Z");
        assertThat(cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, true, "operator")).candidateRunCount()).isOne();

        jdbc.update("UPDATE runs SET external_gate_retry_reserved_at=now() WHERE id=?", runId);
        assertThatThrownBy(() -> cleanupTransactions.purgeRunData(List.of(runId), Instant.now(), false, "operator"))
                .isInstanceOf(ConflictException.class);
        assertThat(runExists(runId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT external_gate_retry_reserved_at IS NOT NULL FROM runs WHERE id=?", Boolean.class, runId)).isTrue();
        assertThat(pendingFor(owner)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_purge_audit", Integer.class)).isZero();
    }

    @Test
    void retentionContinuesAcrossPageBoundariesAfterInvalidPathAndKeepsRecentOrProtectedRuns() {
        Path root = temp.resolve("retention-owner");
        String owner = insertWorker(root.toString(), "UNREACHABLE");
        Instant cutoff = Instant.parse("2026-02-01T00:00:00Z");
        UUID foreignPath = UUID.fromString("00000000-0000-0000-0000-000000000003");
        insertRun(foreignPath, owner, temp.resolve("foreign/runs").resolve(foreignPath.toString()));
        UUID eligible = UUID.fromString("00000000-0000-0000-0000-000000000002");
        insertRun(eligible, owner, root.resolve("runs").resolve(eligible.toString()));
        jdbc.update("UPDATE runs SET cleared_at=created_at WHERE id=?", eligible);
        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            insertRun(id, owner, root.resolve("runs").resolve(id.toString()));
        }
        UUID recent = UUID.randomUUID();
        UUID boundary = UUID.randomUUID();
        UUID auditActivity = UUID.randomUUID();
        UUID reserved = UUID.randomUUID();
        UUID protectedRun = UUID.randomUUID();
        UUID waiting = UUID.randomUUID();
        UUID crashed = UUID.randomUUID();
        List<UUID> kept = List.of(recent, boundary, auditActivity, reserved, protectedRun, waiting, crashed);
        for (UUID id : kept) insertRun(id, owner, root.resolve("runs").resolve(id.toString()));
        jdbc.update("UPDATE runs SET finished_at=? WHERE id=?", java.sql.Timestamp.from(cutoff.plusSeconds(1)), recent);
        jdbc.update("UPDATE runs SET finished_at=? WHERE id=?", java.sql.Timestamp.from(cutoff), boundary);
        jdbc.update("""
                INSERT INTO audit_events(id,run_id,sequence_no,event_type,event_time,actor_type,actor_id)
                VALUES (?,?,1,'run_completed',?,'SYSTEM','runtime')
                """, UUID.randomUUID(), auditActivity, java.sql.Timestamp.from(cutoff.plusSeconds(1)));
        jdbc.update("UPDATE runs SET external_gate_retry_reserved_at=now() WHERE id=?", reserved);
        jdbc.update("UPDATE runs SET benchmark_protected=true WHERE id=?", protectedRun);
        jdbc.update("UPDATE runs SET status='WAITING_GATE' WHERE id=?", waiting);
        jdbc.update("UPDATE runs SET status='CRASHED' WHERE id=?", crashed);

        // The entire manual operation must fail before adding any jobs or deleting any rows.
        assertThatThrownBy(() -> cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(cutoff, true, "operator")))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> cleanupTransactions.purgeRunData(List.of(eligible, foreignPath), Instant.now(), false, "operator"))
                .isInstanceOf(ConflictException.class);
        assertThat(runExists(eligible)).isTrue();
        assertThat(pendingFor(owner)).isEmpty();

        UUID invocation = UUID.randomUUID();
        assertThat(cleanup.purgeExpired(cutoff, invocation, runner()))
                .isEqualTo(new RunPurgeUseCase.AgePurgeResult(101, 0, 1, true));
        assertThat(pendingFor(owner)).hasSize(101);
        assertThat(runExists(eligible)).isFalse();
        assertThat(runExists(foreignPath)).isTrue();
        assertThat(kept).allMatch(this::runExists);
        assertThat(cleanup.purgeExpired(cutoff, invocation, runner()))
                .isEqualTo(new RunPurgeUseCase.AgePurgeResult(101, 0, 1, true));
        assertThat(pendingFor(owner)).hasSize(101);
    }

    @Test
    void retentionRechecksActivityAndRegistrationAndSkipsConcurrentDeletion() {
        Path root = temp.resolve("retention-recheck");
        String owner = insertWorker(root.toString(), "UNREACHABLE");
        Path changedRoot = temp.resolve("retention-changed");
        String changedOwner = insertWorker(changedRoot.toString(), "READY");
        UUID recent = UUID.randomUUID();
        UUID deleted = UUID.randomUUID();
        UUID badRegistration = UUID.randomUUID();
        insertRun(recent, owner, root.resolve("runs").resolve(recent.toString()));
        insertRun(deleted, owner, root.resolve("runs").resolve(deleted.toString()));
        insertRun(badRegistration, changedOwner, changedRoot.resolve("runs").resolve(badRegistration.toString()));
        Instant cutoff = Instant.parse("2026-02-01T00:00:00Z");
        var first = new AtomicBoolean(true);
        var result = cleanup.purgeExpired(cutoff, UUID.randomUUID(), new RunPurgeUseCase.TransactionRunner() {
            @Override
            public <T> T transaction(Supplier<T> operation) {
                if (first.getAndSet(false)) {
                    jdbc.update("UPDATE runs SET finished_at=now() WHERE id=?", recent);
                    cleanupTransactions.purgeRunData(List.of(deleted), Instant.now(), false, "operator");
                    jdbc.update("UPDATE run_workers SET workspace_root=? WHERE worker_id=?", root.toString(), changedOwner);
                }
                return runner().transaction(operation);
            }
        });
        assertThat(result).isEqualTo(new RunPurgeUseCase.AgePurgeResult(0, 2, 1, true));
        assertThat(runExists(recent)).isTrue();
        assertThat(runExists(badRegistration)).isTrue();
        assertThat(runExists(deleted)).isFalse();
        assertThat(pendingFor(owner)).hasSize(1);
        assertThat(pendingFor(changedOwner)).isEmpty();
    }

    private RunPurgeUseCase.TransactionRunner runner() {
        return new RunPurgeUseCase.TransactionRunner() {
            @Override
            public <T> T transaction(Supplier<T> operation) {
                return new TransactionTemplate(transactions).execute(status -> operation.get());
            }
        };
    }

    private UUID insertAttempt(UUID runId, String nodeId, String nodeKind) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,finished_at,current_line)
                VALUES (?,?,?,?,1,'SUCCEEDED',now(),now(),true)
                """, id, runId, nodeId, nodeKind);
        return id;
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
        jdbc.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,
                    created_by,created_at,updated_at)
                VALUES (?,?,'test@1','[]','actor',now(),now())
                """, basketId, projectId);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','actor',now(),now())
                """, benchmarkId, projectId, basketId);
        return insertBenchmarkRun(benchmarkId, "COMPLETED");
    }

    private UUID insertBenchmarkRun(UUID benchmarkId, String status) {
        UUID runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO benchmark_runs(id,project_id,benchmark_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                VALUES (?,?,?,'test@1','test@2','FINAL','AUTOMATIC',?,'{}','actor',now())
                """, runId, projectId, benchmarkId, status);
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
