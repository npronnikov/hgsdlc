package ru.hgd.sdlc.lab.runtime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.service.RunCleanupTxService;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class LabDataReset {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final RunWorkerApplicationService workers;
    private final RunCleanupTxService cleanup;
    private final WorkspacePurgeService workspacePurge;

    public LabDataReset(JdbcTemplate db, TransactionTemplate transactions, RunWorkerApplicationService workers,
                        RunCleanupTxService cleanup, WorkspacePurgeService workspacePurge) {
        this.db = db;
        this.transactions = transactions;
        this.workers = workers;
        this.cleanup = cleanup;
        this.workspacePurge = workspacePurge;
    }

    int clear() throws InterruptedException {
        transactions.executeWithoutResult(status -> {
            db.execute("SET LOCAL lock_timeout = '3s'");
            workers.requestStopsForReset();
        });
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (workers.hasRunsToStop()) {
            if (System.nanoTime() >= deadline) {
                throw new ConflictException("Не дождались остановки всех Run. Проверьте доступность их воркеров и повторите очистку.");
            }
            Thread.sleep(150);
        }
        int deleted = transactions.execute(status -> purge());
        deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (workspacePurge.pending()) {
            if (System.nanoTime() >= deadline) {
                throw new ConflictException("Данные Run удалены из БД, но не все воркеры подтвердили удаление каталогов. Повторите после их возвращения.");
            }
            Thread.sleep(150);
        }
        db.update("DELETE FROM lab_workspace_purge WHERE completed_at IS NOT NULL");
        return deleted;
    }

    private int purge() {
        db.execute("SET LOCAL lock_timeout = '3s'");
        db.execute("LOCK TABLE runs IN SHARE ROW EXCLUSIVE MODE");
        if (workers.hasRunsToStop()) {
            throw new ConflictException("Во время очистки появился активный Run. Повторите очистку.");
        }
        var runs = db.queryForList("SELECT id FROM runs ORDER BY id", UUID.class);
        if (!runs.isEmpty()) {
            var gates = db.queryForList("SELECT id FROM gate_instances", UUID.class);
            cleanup.purgeRunData(runs, gates, Instant.now(), true, "lab-reset");
        }
        db.update("DELETE FROM run_worker_trace");
        db.update("DELETE FROM run_worker_trace_lock");
        db.update("DELETE FROM run_workspace_cleanup_log");
        db.update("DELETE FROM run_purge_audit");
        db.update("DELETE FROM idempotency_keys");
        return runs.size();
    }
}
