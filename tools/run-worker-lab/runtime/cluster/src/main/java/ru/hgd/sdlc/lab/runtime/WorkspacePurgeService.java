package ru.hgd.sdlc.lab.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Reset's post-commit filesystem phase. Each worker acknowledges only its own disk. */
@Service
public class WorkspacePurgeService {
    private static final Logger log = LoggerFactory.getLogger(WorkspacePurgeService.class);
    private final JdbcTemplate db;
    private final WorkerRegistryService registry;
    private final WorkspaceCleanupOwnership ownership;
    private final RunCleanupService cleanup;
    private final ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceCleanupService evidenceCleanup;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService filesystem = java.util.concurrent.Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("worker-workspace-purge").factory());

    public WorkspacePurgeService(JdbcTemplate db, WorkerRegistryService registry,
                                 WorkspaceCleanupOwnership ownership, RunCleanupService cleanup,
                                 ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceCleanupService evidenceCleanup) {
        this.db = db;
        this.registry = registry;
        this.ownership = ownership;
        this.cleanup = cleanup;
        this.evidenceCleanup = evidenceCleanup;
    }

    public void requestDrain() {
        if (!scheduled.compareAndSet(false, true)) return;
        try {
            filesystem.execute(() -> {
                try { drainLocal(); }
                finally { scheduled.set(false); }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            scheduled.set(false);
        }
    }

    @jakarta.annotation.PreDestroy
    void close() { filesystem.shutdownNow(); }

    public void drainLocal() {
        if (!registry.isRegisteredReady() || !running.compareAndSet(false, true)) return;
        try {
            for (var task : db.queryForList("SELECT run_id,workspace_root,target_kind FROM lab_workspace_purge WHERE worker_id=? AND completed_at IS NULL",
                    registry.workerId())) {
                UUID id = (UUID) task.get("run_id");
                String kind = (String) task.get("target_kind");
                Path root = Path.of((String) task.get("workspace_root"));
                try {
                    if ("BENCHMARK_EVIDENCE".equals(kind)) {
                        Path expected = ownership.workspaceRoot().resolve("benchmark-evidence").resolve(id.toString());
                        if (!root.equals(expected) || (java.nio.file.Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                && !root.toRealPath().equals(expected))) throw new java.io.IOException("Evidence root differs from this worker's root");
                        evidenceCleanup.deleteTree(id);
                    } else {
                        ownership.requirePurgeRoot(id, root);
                        cleanup.deleteWorkspaceDirectory(root);
                    }
                    db.update("UPDATE lab_workspace_purge SET completed_at=clock_timestamp(),last_error=null WHERE worker_id=? AND run_id=? AND target_kind=?",
                            registry.workerId(), id, kind);
                } catch (Exception failure) {
                    String error = failure.getClass().getSimpleName() + ": " + failure.getMessage();
                    int changed = db.update("""
                            UPDATE lab_workspace_purge SET last_error=? WHERE worker_id=? AND run_id=? AND target_kind=?
                            AND last_error IS DISTINCT FROM ?
                            """, error, registry.workerId(), id, kind, error);
                    if (changed > 0) log.warn("Workspace purge pending run={} worker={}: {}", id, registry.workerId(), error);
                }
            }
        } finally { running.set(false); }
    }

    boolean pending() {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT FROM lab_workspace_purge WHERE completed_at IS NULL)", Boolean.class));
    }
}
