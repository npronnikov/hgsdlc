package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BenchmarkJudgeServiceRetryTest {
    @Test
    void rerunsACompletedVerdictButNeverStartsAnOverlappingAttempt() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:judge_retry_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, status VARCHAR(32), finished_at TIMESTAMP, resource_version BIGINT)");
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, status VARCHAR(32),
                    judge_status VARCHAR(32), dispatch_lease_until TIMESTAMP, error_code VARCHAR(128),
                    error_message VARCHAR(1024), resource_version BIGINT, source_run_id UUID, candidate_run_id UUID)
                """);
        jdbc.execute("CREATE TABLE benchmark_case_evidence(run_case_id UUID PRIMARY KEY)");
        UUID runId = UUID.randomUUID();
        UUID caseId = UUID.randomUUID();
        jdbc.update("INSERT INTO benchmark_runs VALUES(?,?,NULL,0)", runId, "COMPLETED");
        jdbc.update("INSERT INTO benchmark_run_cases(id, benchmark_run_id, status, judge_status, resource_version, source_run_id, candidate_run_id) VALUES(?,?,?,?,?,?,?)",
                caseId, runId, "EVALUATED", "VALID", 0, UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?)", caseId);
        BenchmarkJudgeService service = new BenchmarkJudgeService(jdbc, new ObjectMapper(), null, null, null, null, null, null);

        service.retry(caseId);

        assertEquals("JUDGING", jdbc.queryForObject("SELECT status FROM benchmark_run_cases WHERE id=?", String.class, caseId));
        assertEquals("PENDING", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases WHERE id=?", String.class, caseId));
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_runs WHERE id=?", String.class, runId));
        assertThrows(ConflictException.class, () -> service.retry(caseId));
    }
}
