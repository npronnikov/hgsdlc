package ru.hgd.sdlc.lab.runtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Adapts the production cleanup's owner and root guard to assignment directories. */
@Service
public class WorkspaceCleanupOwnership {
    private final JdbcTemplate db;
    private final WorkerRegistryService registry;
    private final Path workspace;

    public WorkspaceCleanupOwnership(JdbcTemplate db, WorkerRegistryService registry,
                                     @Value("${lab.worker.workspace}") Path workspace) throws IOException {
        this.db = db;
        this.registry = registry;
        this.workspace = workspace.toRealPath();
    }

    public Path workspaceRoot() { return workspace; }

    public List<RunCleanupCandidate> candidates() {
        if (!registry.isRegisteredReady()) return List.of();
        return db.query("""
                SELECT id,status,created_at,queued_at,started_at,finished_at,workspace_root,benchmark_protected
                FROM runs WHERE worker_id=? ORDER BY created_at DESC
                """, (row, index) -> new RunCleanupCandidate(
                row.getObject("id", UUID.class), RunStatus.valueOf(row.getString("status")),
                instant(row, "created_at"), instant(row, "queued_at"), instant(row, "started_at"),
                instant(row, "finished_at"), row.getString("workspace_root"), row.getBoolean("benchmark_protected")),
                registry.workerId()).stream().filter(this::owns).toList();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    void requirePurgeRoot(UUID id, Path root) throws IOException {
        Path expected = workspace.resolve(id.toString());
        if (!root.equals(expected) || (java.nio.file.Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && !root.toRealPath().equals(expected))) {
            throw new IOException("Purge directory differs from this worker's Run root");
        }
    }

    public boolean owns(RunCleanupCandidate candidate) {
        if (candidate.workspaceRoot() == null) return false;
        return validRoot(candidate.id(), Path.of(candidate.workspaceRoot()));
    }

    public boolean validRoot(UUID runId, Path root) {
        if (!registry.isRegisteredReady()) return false;
        var versions = db.queryForList("SELECT assignment_version FROM runs WHERE id=? AND worker_id=? AND workspace_root=?",
                Long.class, runId, registry.workerId(), root.toString());
        if (versions.isEmpty()) return false;
        Path legacy = workspace.resolve(runId.toString());
        Path assigned = legacy.resolve("assignment-" + versions.getFirst());
        Path normalized = root.toAbsolutePath().normalize();
        if (!normalized.equals(assigned) && !normalized.equals(legacy)) return false;
        try {
            // Refuse a replaced assignment or any symlink in its parents.
            return root.toRealPath().equals(normalized);
        } catch (IOException absent) {
            return false;
        }
    }
}
