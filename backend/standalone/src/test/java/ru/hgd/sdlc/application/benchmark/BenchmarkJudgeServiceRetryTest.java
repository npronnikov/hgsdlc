package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BenchmarkJudgeServiceRetryTest {
    private final JdbcTemplate jdbc = spy(new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:judge_retry_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1")));
    private final UUID runId = UUID.randomUUID(), caseId = UUID.randomUUID();
    private final TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    private final BenchmarkJudgeService service = new BenchmarkJudgeService(jdbc, new ObjectMapper(), null, null,
            null, null, null, tx.getTransactionManager(), null);

    BenchmarkJudgeServiceRetryTest() {
        jdbc.execute("CREATE TABLE benchmark_runs(id UUID PRIMARY KEY, status VARCHAR(32), finished_at TIMESTAMP, resource_version BIGINT)");
        jdbc.execute("""
                CREATE TABLE benchmark_run_cases(id UUID PRIMARY KEY, benchmark_run_id UUID, status VARCHAR(32),
                    judge_status VARCHAR(32), dispatch_token UUID, dispatch_lease_until TIMESTAMP, error_code VARCHAR(128),
                    error_message VARCHAR(1024), health_reason VARCHAR, health_checked_at TIMESTAMP,
                    resource_version BIGINT, source_run_id UUID, candidate_run_id UUID)
                """);
        jdbc.execute("CREATE TABLE benchmark_case_evidence(run_case_id UUID PRIMARY KEY)");
        jdbc.update("INSERT INTO benchmark_runs VALUES(?, 'COMPLETED', CURRENT_TIMESTAMP, 0)", runId);
        jdbc.update("""
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, status, judge_status, resource_version,
                    source_run_id, candidate_run_id, dispatch_token, dispatch_lease_until, error_code, error_message,
                    health_reason, health_checked_at)
                VALUES(?,?,'EVALUATED','VALID',0,?,?,?,CURRENT_TIMESTAMP,'OLD','old error','old health error',CURRENT_TIMESTAMP)
                """, caseId, runId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EVALUATED", "EVALUATION_FAILED"})
    void rerunsEvaluationButNeverStartsAnOverlappingAttempt(String status) {
        jdbc.update("UPDATE benchmark_run_cases SET status=?", status);
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?)", caseId);

        retry();

        assertEquals("JUDGING", caseStatus());
        assertEquals("PENDING", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_runs", String.class));
        assertThrows(ConflictException.class, this::retry);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void evidenceFailureAlwaysRetriesPreparationEvenWithoutAnEvidenceRecord(boolean hasEvidence) {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED'");
        if (hasEvidence) jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?)", caseId);

        retry();

        assertEquals("EVIDENCE_PENDING", caseStatus());
        assertEquals("NOT_RUN", jdbc.queryForObject("SELECT judge_status FROM benchmark_run_cases", String.class));
        for (String column : new String[] {"dispatch_token", "dispatch_lease_until", "error_code", "error_message", "health_reason", "health_checked_at"}) {
            assertNull(jdbc.queryForMap("SELECT " + column + " FROM benchmark_run_cases").get(column.toUpperCase()));
        }
        assertEquals("RUNNING", jdbc.queryForObject("SELECT status FROM benchmark_runs", String.class));
        assertNull(jdbc.queryForObject("SELECT finished_at FROM benchmark_runs", java.sql.Timestamp.class));
        assertThrows(ConflictException.class, this::retry);
    }

    @Test
    void concurrentRetryRequestsQueueOnlyOnce() {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED'");
        CountDownLatch start = new CountDownLatch(1);
        java.util.function.Supplier<Boolean> attempt = () -> {
            try {
                if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("Retry did not start");
                retry();
                return true;
            } catch (ConflictException ex) {
                return false;
            } catch (InterruptedException ex) {
                throw new RuntimeException(ex);
            }
        };
        var first = CompletableFuture.supplyAsync(attempt);
        var second = CompletableFuture.supplyAsync(attempt);
        start.countDown();

        assertEquals(1, (first.orTimeout(10, TimeUnit.SECONDS).join() ? 1 : 0)
                + (second.orTimeout(10, TimeUnit.SECONDS).join() ? 1 : 0));
        assertEquals("EVIDENCE_PENDING", caseStatus());
        assertEquals(1, jdbc.queryForObject("SELECT resource_version FROM benchmark_runs", Integer.class));
    }

    @Test
    void locksParentBeforeChangingTheCaseToSerializeWithReportPublication() {
        jdbc.update("INSERT INTO benchmark_case_evidence VALUES(?)", caseId);
        clearInvocations(jdbc);

        retry();

        var order = inOrder(jdbc);
        order.verify(jdbc).queryForList(contains("FOR UPDATE"), eq(UUID.class), eq(runId));
        order.verify(jdbc).update(startsWith("UPDATE benchmark_run_cases"), eq(caseId));
    }

    @Test
    void failureReopeningParentRollsBackTheCaseRetry() {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED'");
        doThrow(new IllegalStateException("parent update failed")).when(jdbc)
                .update(startsWith("UPDATE benchmark_runs SET status='RUNNING'"), any(Object[].class));

        assertThrows(IllegalStateException.class, this::retry);

        assertEquals("EVIDENCE_FAILED", caseStatus());
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM benchmark_runs", String.class));
        assertEquals("old error", jdbc.queryForObject("SELECT error_message FROM benchmark_run_cases", String.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"source_run_id", "candidate_run_id"})
    void explicitlyPurgedRunCannotBeRetried(String column) {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED', " + column + "=NULL");
        assertThrows(ConflictException.class, this::retry);
        assertEquals("EVIDENCE_FAILED", caseStatus());
    }

    @Test
    void failedEvaluationStillRequiresEvidence() {
        jdbc.update("UPDATE benchmark_run_cases SET status='EVALUATION_FAILED'");
        assertThrows(ConflictException.class, this::retry);
    }

    private void retry() {
        tx.executeWithoutResult(ignored -> service.retry(caseId));
    }

    private String caseStatus() {
        return jdbc.queryForObject("SELECT status FROM benchmark_run_cases", String.class);
    }
}
