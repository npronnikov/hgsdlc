package ru.hgd.sdlc.application.benchmark;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

public class OwnedBenchmarkCaseStop {
    private final JdbcTemplate jdbc;
    private final ExecutionCancelUseCase cancellation;
    private final TransactionTemplate transactions;

    public OwnedBenchmarkCaseStop(JdbcTemplate jdbc, ExecutionCancelUseCase cancellation,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.cancellation = cancellation;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void cancel(UUID caseId, User actor) {
        UUID candidate = transactions.execute(ignored -> cancelOwnedCase(caseId));
        if (candidate != null) {
            cancellation.cancelRun(candidate, actor);
        }
    }

    private UUID cancelOwnedCase(UUID caseId) {
        record Parent(UUID id, String status) {}
        // Serialize sibling cancellations before either transaction changes its case.
        var parents = jdbc.query("""
                SELECT id, status FROM benchmark_runs
                WHERE id = (SELECT benchmark_run_id FROM benchmark_run_cases WHERE id=?)
                FOR UPDATE
                """, (row, index) -> new Parent(row.getObject("id", UUID.class), row.getString("status")), caseId);
        if (parents.isEmpty()) {
            throw new NotFoundException("Benchmark case not found: " + caseId);
        }
        var parent = parents.getFirst();
        if (!"RUNNING".equals(parent.status())) {
            throw new ConflictException("Benchmark case cannot be cancelled in its current state");
        }
        var linked = jdbc.queryForList("""
                SELECT candidate_run_id FROM benchmark_run_cases
                WHERE id=? AND benchmark_run_id=? AND candidate_run_id IS NOT NULL
                    AND status IN ('PREPARING','RUNNING','ASSISTANCE_REQUIRED')
                """, UUID.class, caseId, parent.id());
        if (!linked.isEmpty()) {
            return linked.getFirst();
        }
        var now = Timestamp.from(Instant.now());
        int cancelled = jdbc.update("""
                UPDATE benchmark_run_cases
                SET status='CANCELLED', finished_at=?, dispatch_lease_until=NULL, resource_version=resource_version+1
                WHERE id=? AND benchmark_run_id=? AND status='PENDING'
                    AND candidate_run_id IS NULL AND candidate_run_uuid IS NULL
                """, now, caseId, parent.id());
        if (cancelled != 1) {
            throw new ConflictException("Benchmark case cannot be cancelled in its current state");
        }
        BenchmarkRunCompletion.finishParentIfTerminal(jdbc, parent.id());
        return null;
    }
}
