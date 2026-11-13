package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkJudgeLogServiceTest {
    @TempDir Path temp;

    @Test
    void readsOnlyTheRequestedEvaluationLogInBoundedChunks() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:judge_logs_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID NOT NULL)");
        jdbc.execute("CREATE TABLE benchmark_case_evidence(run_case_id UUID PRIMARY KEY, root_path VARCHAR(2048) NOT NULL)");
        jdbc.execute("CREATE TABLE benchmark_evaluations(id UUID PRIMARY KEY, run_case_id UUID NOT NULL, attempt_no INT NOT NULL, status VARCHAR(32) NOT NULL)");
        UUID runId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        UUID evaluationId = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_run_cases VALUES(?,?)", caseId, runId);
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?,?)", caseId, temp.toString());
        jdbc.update("INSERT INTO benchmark_evaluations VALUES(?,?,?,?)", evaluationId, caseId, 2, "RUNNING");
        Path judge = Files.createDirectory(temp.resolve("judge"));
        Files.writeString(judge.resolve("attempt-2.stdout.log"), "first\nsecond\n");
        Files.writeString(judge.resolve("attempt-2.stderr.log"), "warning\n");
        BenchmarkJudgeLogService service = new BenchmarkJudgeLogService(jdbc);

        var first = service.read(runId, caseId, evaluationId, "stdout", 0);
        assertEquals("first\nsecond\n", first.content());
        assertEquals(13, first.offset());
        assertTrue(first.running());
        assertEquals("", service.read(runId, caseId, evaluationId, "stdout", first.offset()).content());
        assertEquals("warning\n", service.read(runId, caseId, evaluationId, "stderr", 0).content());
        assertThrows(NotFoundException.class, () -> service.read(UUID.randomUUID(), caseId, evaluationId, "stdout", 0));
        assertThrows(ValidationException.class, () -> service.read(runId, caseId, evaluationId, "prompt", 0));
        assertThrows(ValidationException.class, () -> service.read(runId, caseId, evaluationId, "stdout", -1));
    }
}
