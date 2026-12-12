package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BenchmarkEvidenceRecoveryTest {
    @TempDir Path workspace;
    final ObjectMapper json = new ObjectMapper();
    final UUID benchmark = UUID.randomUUID(), caseId = UUID.randomUUID(), config = UUID.randomUUID();
    JdbcTemplate jdbc;
    RunEntity source, candidate;
    Path sourceRoot, candidateRoot;
    ExecutionRunRepository runs;
    RunWorkspacePaths paths;
    SettingsService settings;
    BenchmarkBasketService baskets;
    BenchmarkEvidenceService evidence;
    BenchmarkJudgeService judges;
    AcpRuntimePort acp = mock(AcpRuntimePort.class);
    AcpProcessLifecyclePort processes = mock(AcpProcessLifecyclePort.class);

    @BeforeEach
    void setUp() throws Exception {
        jdbc = spy(database());
        when(processes.reserveBenchmarkSlot(any())).thenReturn(true);

        source = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.COMPLETED)
                .benchmarkProtected(true).flowSnapshotJson("{}").build();
        candidate = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.COMPLETED)
                .benchmarkProtected(true).flowSnapshotJson("{}").build();
        sourceRoot = Files.createDirectories(workspace.resolve("source run"));
        candidateRoot = Files.createDirectories(workspace.resolve("candidate run"));
        Path sourceRepo = Files.createDirectories(sourceRoot.resolve("app"));
        git(sourceRepo, "init");
        git(sourceRepo, "config", "user.email", "test@example.invalid");
        git(sourceRepo, "config", "user.name", "Test");
        Files.writeString(sourceRepo.resolve("result.txt"), "initial\n");
        git(sourceRepo, "add", ".");
        git(sourceRepo, "commit", "-m", "initial");
        String base = git(sourceRepo, "rev-parse", "HEAD");
        git(candidateRoot, "clone", sourceRepo.toString(), "app");
        Files.writeString(sourceRepo.resolve("result.txt"), "reference change\n");
        Files.writeString(candidateRoot.resolve("app/result.txt"), "candidate change\n");
        for (Path root : List.of(sourceRoot, candidateRoot)) {
            Files.createDirectories(root.resolve(".hgsdlc"));
            Files.writeString(root.resolve(".hgsdlc/report.txt"), "runtime report");
        }
        String sourceManifest = json.writeValueAsString(Map.of("repositories", Map.of("app", Map.of("base_sha", base))));
        jdbc.update("INSERT INTO benchmark_runs VALUES(?, 'RUNNING', ?, CURRENT_TIMESTAMP, NULL, 0, ?)",
                benchmark, "{\"repository_aliases\":[\"app\"]}", config);
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_id,candidate_run_id,
                    source_manifest_json,status,feature_request,resource_version)
                VALUES(?,?,1,?,?,?,'EVIDENCE_PENDING','Compare the feature',0)
                """, caseId, benchmark, source.getId(), candidate.getId(), sourceManifest);
        jdbc.update("INSERT INTO benchmark_judge_configs VALUES(?, 'test', ?, '[]', '[]', ?, 'schema-hash')",
                config, "Legacy instruction: compare ../base and ../challenger.", BenchmarkJudgeDefaults.CORE_SCHEMA);
        runs = mock(ExecutionRunRepository.class);
        when(runs.findById(source.getId())).thenReturn(Optional.of(source));
        when(runs.findById(candidate.getId())).thenReturn(Optional.of(candidate));
        paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(source)).thenReturn(sourceRoot);
        when(paths.resolveRunWorkspaceRoot(candidate)).thenReturn(candidateRoot);
        settings = mock(SettingsService.class);
        when(settings.getWorkspaceRoot()).thenReturn(workspace.toString());
        baskets = mock(BenchmarkBasketService.class);
        when(baskets.health(source.getId(), List.of("app")))
                .thenReturn(new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));

        evidence = new BenchmarkEvidenceService(jdbc, runs, baskets, paths, settings, json,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        judges = judgeService();
        when(acp.executeNodeTurn(any())).thenReturn(result());
    }

    @ParameterizedTest
    @ValueSource(strings = {"benchmark_case_evidence", "benchmark_process_metrics"})
    void restartAfterEvidenceDirectoryPublishedReusesFilesAndCreatesOneEvidenceRecord(String interruptedTable) throws Exception {
        doThrow(new ProcessDeath()).doCallRealMethod().when(jdbc)
                .update(startsWith("INSERT INTO " + interruptedTable), any(Object[].class));
        assertThrows(ProcessDeath.class, evidence::collectPending);
        assertEquals("EVIDENCE_COLLECTING", status());
        Path manifest = workspace.resolve("benchmark-evidence/" + benchmark + "/case-1/judge/evidence-manifest.json");
        String frozen = Files.readString(manifest);
        expire();
        new BenchmarkEvidenceService(jdbc, runs, baskets, paths, settings, json,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource())).collectPending();
        evidence.collectPending();
        assertEquals("JUDGING", status());
        assertEquals(frozen, Files.readString(manifest));
        assertEquals(1, count("benchmark_case_evidence"));
        assertEquals(1, count("benchmark_process_metrics"));
    }

    @Test
    void retriesTransientCollectionFailureFromPreparationThroughEvaluation() {
        when(baskets.health(source.getId(), List.of("app"))).thenThrow(new IllegalStateException("temporary fsck failure"))
                .thenReturn(new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));
        evidence.collectPending();
        assertEquals("EVIDENCE_FAILED", status());
        assertEquals("EVIDENCE_FAILED", jdbc.queryForObject("SELECT error_code FROM benchmark_run_cases", String.class));
        assertEquals("temporary fsck failure", jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases", String.class));
        assertEquals("NOT_RUN", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        jdbc.update("UPDATE benchmark_runs SET status='COMPLETED', finished_at=CURRENT_TIMESTAMP");

        retry();
        assertEquals("EVIDENCE_PENDING", status());
        verifyNoInteractions(acp);
        assertEquals(0, count("benchmark_case_evidence"));
        evidence.collectPending();
        judges.judgePending();

        assertEquals("EVALUATED", status());
        assertEquals("HEALTHY", jdbc.queryForObject("SELECT availability_status FROM benchmark_run_cases", String.class));
        assertNull(jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases", String.class));
        assertNull(jdbc.queryForObject("SELECT health_reason FROM benchmark_run_cases", String.class));
        assertEquals(RunStatus.COMPLETED, candidate.getStatus());
        verify(runs, never()).save(any());
        verify(acp).executeNodeTurn(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"benchmark_case_evidence", "benchmark_process_metrics"})
    void retryAfterPublishedFilesAndDatabaseFailureReusesFrozenEvidence(String failedTable) throws Exception {
        doThrow(new IllegalStateException("temporary evidence persistence failure")).doCallRealMethod().when(jdbc)
                .update(startsWith("INSERT INTO " + failedTable), any(Object[].class));
        evidence.collectPending();
        assertEquals("EVIDENCE_FAILED", status());
        Path manifest = evidenceRoot().resolve("judge/evidence-manifest.json");
        String frozen = Files.readString(manifest);

        retry();
        evidence.collectPending();
        evidence.collectPending();
        judges.judgePending();

        assertEquals("EVALUATED", status());
        assertEquals(frozen, Files.readString(manifest));
        assertEquals(1, count("benchmark_case_evidence"));
        assertEquals(1, count("benchmark_process_metrics"));
        assertEquals(1, count("benchmark_evaluations"));
    }

    @Test
    void failedJudgeAvailabilityCheckPublishesCommonErrorAndRetryKeepsAttemptHistory() throws Exception {
        evidence.collectPending();
        judges.judgePending();
        Path judge = evidenceRoot().resolve("judge");
        String frozen = Files.readString(judge.resolve("evidence-manifest.json"));
        Files.writeString(judge.resolve("attempt-1.stdout.log"), "previous attempt log");
        retry();
        when(baskets.health(source.getId(), List.of("app"))).thenThrow(new IllegalStateException("temporary availability failure"))
                .thenReturn(new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));
        judges.judgePending();
        assertEquals("EVIDENCE_FAILED", status());
        assertEquals("EVIDENCE_FAILED", jdbc.queryForObject("SELECT error_code FROM benchmark_run_cases", String.class));
        assertEquals("temporary availability failure", jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases", String.class));
        assertEquals("temporary availability failure", jdbc.queryForObject("SELECT health_reason FROM benchmark_run_cases", String.class));
        assertEquals(List.of("VALID"), evaluationStatuses());

        retry();
        evidence.collectPending();
        judges.judgePending();

        assertEquals("EVALUATED", status());
        assertEquals(List.of("VALID", "VALID"), evaluationStatuses());
        assertEquals("previous attempt log", Files.readString(judge.resolve("attempt-1.stdout.log")));
        assertEquals(frozen, Files.readString(judge.resolve("evidence-manifest.json")));
        assertEquals(1, count("benchmark_case_evidence"));
        assertEquals(1, count("benchmark_process_metrics"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"patches/app-base.patch", "process-metrics.json", "evidence-manifest.json"})
    void retryReportsCorruptPublishedEvidenceWithoutOverwritingItOrLaunchingJudge(String file) throws Exception {
        evidence.collectPending();
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED'");
        Path corrupted = evidenceRoot().resolve("judge").resolve(file);
        Files.writeString(corrupted, "corrupted evidence");

        retry();
        evidence.collectPending();
        judges.judgePending();

        assertEquals("EVIDENCE_FAILED", status());
        assertTrue(jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases", String.class).contains("Frozen evidence"));
        assertEquals("corrupted evidence", Files.readString(corrupted));
        verifyNoInteractions(acp);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleCollectionWorkerCannotPublishRecordsOrOverwriteNewerState(boolean failOldWorker) {
        when(baskets.health(source.getId(), List.of("app"))).thenAnswer(ignored -> {
            jdbc.update("UPDATE benchmark_run_cases SET dispatch_token=?, status='EVIDENCE_PENDING', error_message=NULL", UUID.randomUUID());
            if (failOldWorker) throw new IllegalStateException("stale error");
            return new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of());
        });

        evidence.collectPending();

        assertEquals("EVIDENCE_PENDING", status());
        assertNull(jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases", String.class));
        assertEquals(0, count("benchmark_case_evidence"));
        assertEquals(0, count("benchmark_process_metrics"));
    }

    static BenchmarkWorkDispatcher inlineWork() {
        SettingsService limits = mock(SettingsService.class);
        when(limits.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        return new BenchmarkWorkDispatcher(Runnable::run, limits);
    }

    private Path evidenceRoot() {
        return workspace.resolve("benchmark-evidence/" + benchmark + "/case-1");
    }

    private void retry() {
        new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()))
                .executeWithoutResult(ignored -> judges.retry(caseId));
    }

    @Test
    void liveEvidenceLeaseIsNotCollected() {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_COLLECTING', dispatch_lease_until=?",
                Timestamp.from(Instant.now().plusSeconds(600)));
        evidence.collectPending();
        assertEquals("EVIDENCE_COLLECTING", status());
        assertEquals(0, count("benchmark_case_evidence"));
    }

    @Test
    void restartInterruptsOnlyExpiredJudgeAndPreservesAttemptHistory() {
        evidence.collectPending();
        when(acp.executeNodeTurn(any())).thenThrow(new ProcessDeath()).thenReturn(result());
        assertThrows(ProcessDeath.class, judges::judgePending);
        judgeService().judgePending();
        assertEquals(1, count("benchmark_evaluations"));
        expire();
        judgeService().judgePending();
        judgeService().judgePending();
        assertEquals(List.of("INTERRUPTED", "VALID"), evaluationStatuses());
        assertEquals("EVALUATED", status());
        verify(acp, times(2)).executeNodeTurn(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lateOldJudgeCannotOverwriteInterruptedAttemptOrNewVerdict(boolean invalidOldResult) {
        evidence.collectPending();
        AtomicBoolean first = new AtomicBoolean(true);
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            if (first.getAndSet(false)) {
                expire();
                judgeService().judgePending();
                return invalidOldResult ? new AcpTurnResult("old", null, "end_turn", "not json") : result();
            }
            return result();
        });
        judges.judgePending();
        assertEquals(List.of("INTERRUPTED", "VALID"), evaluationStatuses());
        assertEquals("EVALUATED", status());
        assertEquals("VALID", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        assertNull(jdbc.queryForObject("SELECT raw_response FROM benchmark_evaluations WHERE attempt_no=1", String.class));
        verify(acp, times(2)).executeNodeTurn(any());
        verify(processes, times(2)).releaseBenchmarkSlot(any());
    }

    @Test
    void anotherSchedulerTickDoesNotStartOverlappingJudgeWhileLeaseIsLive() {
        evidence.collectPending();
        when(acp.executeNodeTurn(any())).thenAnswer(call -> {
            judgeService().judgePending();
            return result();
        });
        judges.judgePending();
        assertEquals(List.of("VALID"), evaluationStatuses());
        verify(acp).executeNodeTurn(any());
    }

    @Test
    void queuedJudgeDoesNotStartAttemptUntilWorkerHasCapacityAndDuplicateTicksDoNotEnqueueAgain() {
        evidence.collectPending();
        List<Runnable> queue = new ArrayList<>();
        BenchmarkJudgeService async = judgeService(queue::add);
        async.judgePending();
        async.judgePending();
        assertEquals(1, queue.size());
        assertEquals("PENDING", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        assertEquals(0, count("benchmark_evaluations"));
        verify(processes, never()).reserveBenchmarkSlot(any());
        when(processes.reserveBenchmarkSlot(any())).thenReturn(false);
        queue.removeFirst().run();
        assertEquals("PENDING", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        assertEquals(0, count("benchmark_evaluations"));
        verifyNoInteractions(acp);
        when(processes.reserveBenchmarkSlot(any())).thenReturn(true);
        async.judgePending();
        queue.removeFirst().run();
        assertEquals("EVALUATED", status());
        assertEquals(1, count("benchmark_evaluations"));
        verify(acp).executeNodeTurn(argThat(request -> request.run().getLaunchSource()
                == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK));
    }

    @Test
    void executorRejectionAndStaleQueuedJudgeDoNotProduceFailedAttempts() {
        evidence.collectPending();
        BenchmarkJudgeService rejected = judgeService(task -> { throw new java.util.concurrent.RejectedExecutionException(); });
        rejected.judgePending();
        assertEquals("PENDING", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        assertEquals(0, count("benchmark_evaluations"));
        verifyNoInteractions(acp);
        List<Runnable> queue = new ArrayList<>();
        BenchmarkJudgeService async = judgeService(queue::add);
        async.judgePending();
        jdbc.update("UPDATE benchmark_run_cases SET status='CANCELLED'");
        queue.removeFirst().run();
        assertEquals("CANCELLED", status());
        assertEquals(0, count("benchmark_evaluations"));
        verify(processes).releaseBenchmarkSlot(any());
        verifyNoInteractions(acp);
    }

    private BenchmarkJudgeService judgeService(org.springframework.core.task.TaskExecutor executor) {
        SettingsService limits = mock(SettingsService.class);
        when(limits.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        return new BenchmarkJudgeService(jdbc, json, acp, processes, runs, baskets,
                mock(BenchmarkJudgeResources.class),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()),
                new BenchmarkWorkDispatcher(executor, limits));
    }

    private BenchmarkJudgeService judgeService() {
        return new BenchmarkJudgeService(jdbc, json, acp, processes, runs, baskets,
                mock(BenchmarkJudgeResources.class),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()), inlineWork());
    }

    private void expire() {
        jdbc.update("UPDATE benchmark_run_cases SET dispatch_lease_until=?", Timestamp.from(Instant.now().minusSeconds(1)));
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM benchmark_run_cases", String.class);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private List<String> evaluationStatuses() {
        return jdbc.queryForList("SELECT status FROM benchmark_evaluations ORDER BY attempt_no", String.class);
    }

    private AcpTurnResult result() {
        return new AcpTurnResult("session", null, "end_turn", """
                {"reference":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0},
                 "challenger":{"completeness":90,"correctness":90,"test_coverage":80,
                  "critical_vulnerabilities":0,"critical_errors":0,
                  "verdict":"PASS","summary":"Equivalent","findings":[]}}
                """);
    }

    /** Simulates process termination, bypassing ordinary recoverable exception handling. */
    private static final class ProcessDeath extends Error {}

    private JdbcTemplate database() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:evidence_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("""
                CREATE TABLE benchmark_runs(id UUID PRIMARY KEY,status VARCHAR,config_json VARCHAR,
                    started_at TIMESTAMP,finished_at TIMESTAMP,resource_version BIGINT,judge_config_id UUID)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY,benchmark_run_id UUID,ordinal INT,
                    source_run_id UUID,candidate_run_id UUID,source_manifest_json VARCHAR,status VARCHAR,
                    dispatch_lease_until TIMESTAMP,dispatch_token UUID,judge_status VARCHAR,
                    error_code VARCHAR,error_message VARCHAR,feature_request VARCHAR,
                    availability_status VARCHAR,health_reason VARCHAR,health_checked_at TIMESTAMP,resource_version BIGINT)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_case_evidence(id UUID,run_case_id UUID,root_path VARCHAR,
                    manifest_json VARCHAR,manifest_sha256 VARCHAR,created_at TIMESTAMP)
                """);
        jdbc.execute("CREATE TABLE benchmark_process_metrics(id UUID,run_case_id UUID,metrics_json VARCHAR,computed_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE node_executions(run_id UUID)");
        jdbc.execute("CREATE TABLE gate_instances(run_id UUID)");
        jdbc.execute("CREATE TABLE audit_events(run_id UUID,event_type VARCHAR)");
        jdbc.execute("""
                CREATE TABLE benchmark_judge_configs(id UUID,model VARCHAR,instruction VARCHAR,
                    skills_json VARCHAR,subagents_json VARCHAR,schema_json VARCHAR,schema_hash VARCHAR)
                """);
        jdbc.execute("""
                CREATE TABLE benchmark_evaluations(id UUID,run_case_id UUID,judge_config_id UUID,attempt_no INT,
                    status VARCHAR,schema_hash VARCHAR,model VARCHAR,instruction_hash VARCHAR,skills_json VARCHAR,
                    subagents_json VARCHAR,created_at TIMESTAMP,finished_at TIMESTAMP,raw_response VARCHAR,
                    reference_result_json VARCHAR,challenger_result_json VARCHAR,validation_errors_json VARCHAR)
                """);
        return jdbc;
    }

    private String git(Path root, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.trim();
    }
}
