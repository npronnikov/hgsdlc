package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantLogs;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkAssistantLogsTest {
    @TempDir Path root;
    final UUID run = UUID.randomUUID(), caseId = UUID.randomUUID(), evaluation = UUID.randomUUID();

    private JdbcTemplate jdbc;
    private Path caseRoot;

    BenchmarkAssistantLogs logs() throws Exception {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:assistant_logs_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        WorkerSchemaTestDatabase.migrate(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        UUID team = UUID.randomUUID(), provider = UUID.randomUUID(), project = UUID.randomUUID();
        UUID basket = UUID.randomUUID(), definition = UUID.randomUUID(), judge = UUID.randomUUID();
        var identity = new Identity("benchmark-log-worker", UUID.randomUUID());
        var workerRoot = root.toRealPath();
        caseRoot = workerRoot.resolve("benchmark-evidence").resolve(run.toString()).resolve("case-1");
        Files.createDirectories(caseRoot.resolve("judge"));
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,'Log team','ACTIVE',now(),now())", team);
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                VALUES (?,'Log SCM','GITHUB',now(),now())
                """, provider);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,'Log project','ACTIVE',?,?,now(),now())
                """, project, team, provider);
        jdbc.update("""
                INSERT INTO benchmark_baskets(id,project_id,reference_flow,repository_aliases_json,created_by,created_at,updated_at)
                VALUES (?,?,'reference@1','[]','operator',now(),now())
                """, basket, project);
        jdbc.update("""
                INSERT INTO benchmarks(id,project_id,basket_id,config_json,created_by,created_at,updated_at)
                VALUES (?,?,?,'{}','operator',now(),now())
                """, definition, project, basket);
        jdbc.update("""
                INSERT INTO benchmark_runs(id,benchmark_id,project_id,basket_id,reference_flow,challenger_flow,
                    comparison_mode,gate_mode,status,config_json,created_by,created_at)
                VALUES (?,?,?,?,'reference@1','challenger@1','FINAL','AUTOMATIC','RUNNING','{}','operator',now())
                """, run, definition, project, basket);
        jdbc.update("""
                INSERT INTO benchmark_judge_configs(id,benchmark_run_id,name,model,instruction,skills_json,subagents_json,
                    schema_json,schema_hash,created_at)
                VALUES (?,?,'Judge','model','instruction','[]','[]','{}','schema',now())
                """, judge, run);
        jdbc.update("UPDATE benchmark_runs SET judge_config_id=? WHERE id=?", judge, run);
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid','READY',now(),1,?,'local')
                """, identity.workerId(), identity.incarnationId(), workerRoot.toString());
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id,benchmark_run_id,ordinal,source_run_uuid,source_manifest_json,
                    feature_request,status,availability_status,worker_id)
                VALUES (?,?,1,?,'{}','case','PENDING','HEALTHY',?)
                """, caseId, run, UUID.randomUUID(), identity.workerId());
        jdbc.update("""
                INSERT INTO benchmark_evaluations(id,run_case_id,judge_config_id,attempt_no,status,schema_hash,
                    model,instruction_hash,skills_json,subagents_json,created_at)
                VALUES (?,?,?,2,'RUNNING','schema','model','instruction','[]','[]',now())
                """, evaluation, caseId, judge);
        jdbc.update("""
                INSERT INTO benchmark_case_evidence(id,run_case_id,root_path,manifest_json,manifest_sha256,created_at)
                VALUES (?,?,?,'{}',?,now())
                """, UUID.randomUUID(), caseId, caseRoot.toString(), "a".repeat(64));
        var local = mock(WorkerRegistrationSession.class);
        when(local.identity()).thenReturn(identity);
        when(local.canAccessOwnedWorkspace()).thenReturn(true);
        var registry = mock(WorkerRegistrationQueries.class);
        when(registry.findByWorkerId(identity.workerId())).thenReturn(Optional.of(new Entry(
                new Registration(identity, URI.create("http://worker.invalid"), workerRoot.toString(), "local", 1),
                State.READY, Instant.now(), 1, false, null)));
        var lookup = new BenchmarkJudgeLogLookup(jdbc, null);
        ReflectionTestUtils.setField(lookup, "ownerSchemaEnabled", true);
        var beans = new StaticListableBeanFactory(Map.of("local", local));
        return new BenchmarkAssistantLogs(new BenchmarkJudgeLogFiles(lookup,
                beans.getBeanProvider(WorkerRegistrationSession.class), registry));
    }

    @AfterEach
    void closeDatabase() {
        if (jdbc != null) {
            jdbc.execute("SHUTDOWN");
        }
    }

    @Test
    void redactsSecretsBeforePagingAndKeepsTailWithExplicitLargeLogLimit() throws Exception {
        var service = logs();
        String token = "sk-" + "X".repeat(45);
        String head = "event\n".repeat(6000) + "{\"type\":\"tool_call\",\"api_token\":\"private-value\"}\n";
        String text = head + "password=" + token + "\n" + "event\n".repeat(400_000) + "Ошибка проверки: missing findings\n";
        Files.writeString(caseRoot.resolve("judge/attempt-2.stdout.log"), text);
        Files.writeString(caseRoot.resolve("judge/attempt-2.stderr.log"), "-----BEGIN PRIVATE KEY-----\nprivate-key-body\n-----END PRIVATE KEY-----\n");
        var files = service.files(run, caseId, evaluation);
        String all = String.join("\n", files.values());
        assertFalse(all.contains(token));
        assertFalse(all.contains("private-value"));
        assertFalse(all.contains("private-key-body"));
        assertTrue(all.contains("Ошибка проверки: missing findings"));
        var index = new ObjectMapper().readTree(files.get("index.json"));
        assertTrue(index.path("stdout").path("truncated").asBoolean());
        assertTrue(index.path("stdout").path("tailOffset").asLong() > 0);
        assertEquals(evaluation.toString(), index.path("evaluationId").asText());
        assertTrue(index.path("stdout").path("running").asBoolean());
        assertTrue(files.entrySet().stream().filter(e -> e.getKey().matches(".*-\\d+\\.txt"))
                .allMatch(e -> e.getValue().length() <= 32 * 1024));
        var preview = service.preview(run, caseId, evaluation);
        assertTrue(preview.toString().contains("missing findings"));
        assertTrue(preview.toString().length() < 8000);
    }

    @Test
    void missingLogsAndForeignEvaluationAreExplicitlyUnavailableOrEmpty() throws Exception {
        var service = logs();
        var files = service.files(run, caseId, evaluation);
        assertEquals(1, files.size()); // index, no invented log contents
        var index = new ObjectMapper().readTree(files.get("index.json"));
        assertEquals(0, index.path("stdout").path("size").asLong());
        assertTrue(index.path("stdout").path("pages").isEmpty());
        String wrong = service.files(run, caseId, UUID.randomUUID()).get("index.json");
        assertTrue(wrong.contains("unavailable"));
    }

    @Test
    void neverFollowsSymlinkToAnotherLog() throws Exception {
        var service = logs();
        Path outside = root.resolve("private.log");
        Files.writeString(outside, "must-not-leak");
        Files.createSymbolicLink(caseRoot.resolve("judge/attempt-2.stdout.log"), outside);
        var files = service.files(run, caseId, evaluation);
        assertFalse(String.join("\n", files.values()).contains("must-not-leak"));
        assertTrue(files.get("index.json").contains("unavailable"));
    }
}
