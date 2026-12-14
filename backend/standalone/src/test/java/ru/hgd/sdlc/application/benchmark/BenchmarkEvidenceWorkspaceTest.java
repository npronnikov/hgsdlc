package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BenchmarkEvidenceWorkspaceTest {
    @TempDir Path workspace;
    static BenchmarkWorkDispatcher inlineWork() {
        SettingsService limits = mock(SettingsService.class);
        when(limits.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(4, 2, 1));
        return new BenchmarkWorkDispatcher(Runnable::run, limits);
    }

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void collectsWithoutCopiesAndJudgeCanEvaluateAndRetryUsingOriginalWorkspaces() throws Exception {
        JdbcTemplate jdbc = database();
        UUID benchmark = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID config = UUID.randomUUID();
        RunEntity source = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.COMPLETED)
                .benchmarkProtected(true).flowSnapshotJson("{}").build();
        RunEntity candidate = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.COMPLETED)
                .benchmarkProtected(true).flowSnapshotJson("{}").build();
        Path sourceRoot = Files.createDirectories(workspace.resolve("source run"));
        Path candidateRoot = Files.createDirectories(workspace.resolve("candidate run"));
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
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(source.getId())).thenReturn(Optional.of(source));
        when(runs.findById(candidate.getId())).thenReturn(Optional.of(candidate));
        RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(source)).thenReturn(sourceRoot);
        when(paths.resolveRunWorkspaceRoot(candidate)).thenReturn(candidateRoot);
        SettingsService settings = mock(SettingsService.class);
        when(settings.getWorkspaceRoot()).thenReturn(workspace.toString());
        BenchmarkBasketService baskets = mock(BenchmarkBasketService.class);
        when(baskets.health(source.getId(), List.of("app")))
                .thenReturn(new BenchmarkSourceHealth(Instant.now(), "HEALTHY", null, Map.of()));

        new BenchmarkEvidenceService(jdbc, runs, baskets, paths, settings, json,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource())).collectPending();

        assertEquals("JUDGING", jdbc.queryForObject("SELECT status FROM benchmark_run_cases", String.class));
        Path evidence = workspace.resolve("benchmark-evidence").resolve(benchmark.toString()).resolve("case-1");
        assertFalse(Files.exists(evidence.resolve("base")));
        assertFalse(Files.exists(evidence.resolve("challenger")));
        Path judge = evidence.resolve("judge");
        assertTrue(Files.readString(judge.resolve("patches/app-base.patch")).contains("+reference change"));
        assertTrue(Files.readString(judge.resolve("patches/app-challenger.patch")).contains("+candidate change"));
        assertEquals(sourceRoot.toString(), json.readTree(Files.readString(judge.resolve("evidence-manifest.json")))
                .path("source_workspace").asText());
        assertTrue(Files.isWritable(sourceRepo.resolve("result.txt")));

        AcpRuntimePort acp = mock(AcpRuntimePort.class);
        List<String> prompts = new ArrayList<>();
        when(acp.executeNodeTurn(any())).thenAnswer(invocation -> {
            AcpRuntimePort.NodeTurnRequest request = invocation.getArgument(0);
            assertEquals(judge, request.runWorkspaceRoot());
            assertEquals(List.of(sourceRoot.toRealPath(), candidateRoot.toRealPath()), request.readOnlyRoots());
            String prompt = Files.readString(request.promptPath());
            assertTrue(prompt.contains("reference_absolute_path"));
            assertTrue(prompt.contains("candidate_absolute_path"));
            assertTrue(prompt.contains("authoritative"));
            prompts.add(prompt);
            return new AcpTurnResult("session", null, "end_turn", """
                    {"reference":{"completeness":90,"correctness":90,"test_coverage":80,
                      "critical_vulnerabilities":0,"critical_errors":0},
                     "challenger":{"completeness":90,"correctness":90,"test_coverage":80,
                      "critical_vulnerabilities":0,"critical_errors":0,
                      "verdict":"PASS","summary":"Equivalent","findings":[]}}
                    """);
        });
        AcpProcessLifecyclePort processes = mock(AcpProcessLifecyclePort.class);
        when(processes.reserveBenchmarkSlot(any())).thenReturn(true);
        BenchmarkJudgeService service = new BenchmarkJudgeService(jdbc, json, acp,
                processes, runs, baskets, mock(BenchmarkJudgeResources.class), new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()), inlineWork());
        service.judgePending();
        assertEquals("EVALUATED", jdbc.queryForObject("SELECT status FROM benchmark_run_cases", String.class));
        service.retry(caseId);
        service.judgePending();
        assertEquals(2, prompts.size());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_evaluations WHERE status='VALID'", Integer.class));

        new BenchmarkEvidenceCleanupService(settings).deleteTree(benchmark);
        assertEquals("reference change\n", Files.readString(sourceRepo.resolve("result.txt")));
        assertEquals("candidate change\n", Files.readString(candidateRoot.resolve("app/result.txt")));
    }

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
