package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantLogs;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BenchmarkAssistantLogsTest {
    @TempDir Path root;
    final UUID run = UUID.randomUUID(), caseId = UUID.randomUUID(), evaluation = UUID.randomUUID();

    BenchmarkAssistantLogs logs() throws Exception {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:assistant_logs_" + UUID.randomUUID()));
        // Keep a connection open via DB_CLOSE_DELAY for the following reads.
        jdbc.execute("SET DB_CLOSE_DELAY -1");
        jdbc.execute("CREATE TABLE benchmark_run_cases(id UUID, benchmark_run_id UUID)");
        jdbc.execute("CREATE TABLE benchmark_evaluations(id UUID, run_case_id UUID, attempt_no INT, status VARCHAR(32))");
        jdbc.execute("CREATE TABLE benchmark_case_evidence(run_case_id UUID, root_path VARCHAR(2048))");
        jdbc.update("INSERT INTO benchmark_run_cases VALUES(?,?)", caseId, run);
        jdbc.update("INSERT INTO benchmark_evaluations VALUES(?,?,2,'RUNNING')", evaluation, caseId);
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?,?)", caseId, root.toString());
        Files.createDirectories(root.resolve("judge"));
        return new BenchmarkAssistantLogs(new BenchmarkJudgeLogFiles(new BenchmarkJudgeLogLookup(jdbc, null), null, null));
    }

    @Test
    void redactsSecretsBeforePagingAndKeepsTailWithExplicitLargeLogLimit() throws Exception {
        var service = logs();
        String token = "sk-" + "X".repeat(45);
        String head = "event\n".repeat(6000) + "{\"type\":\"tool_call\",\"api_token\":\"private-value\"}\n";
        String text = head + "password=" + token + "\n" + "event\n".repeat(400_000) + "Ошибка проверки: missing findings\n";
        Files.writeString(root.resolve("judge/attempt-2.stdout.log"), text);
        Files.writeString(root.resolve("judge/attempt-2.stderr.log"), "-----BEGIN PRIVATE KEY-----\nprivate-key-body\n-----END PRIVATE KEY-----\n");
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
        Files.createSymbolicLink(root.resolve("judge/attempt-2.stdout.log"), outside);
        var files = service.files(run, caseId, evaluation);
        assertFalse(String.join("\n", files.values()).contains("must-not-leak"));
        assertTrue(files.get("index.json").contains("unavailable"));
    }
}
