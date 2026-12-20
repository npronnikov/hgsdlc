package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.result.WorkspaceCleanupQueueStatus;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Repository
public class WorkspaceCleanupQueueImpl implements WorkspaceCleanupQueue {
    private final NamedParameterJdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;

    WorkspaceCleanupQueueImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.dialect = RuntimePersistenceDialect.from(jdbc.getJdbcTemplate());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockOwners(Collection<String> workerIds) {
        if (workerIds.isEmpty()) {
            return true;
        }
        var expected = Set.copyOf(workerIds);
        var actual = jdbc.queryForList("""
                SELECT worker_id FROM run_workers
                WHERE worker_id IN (:workers)
                ORDER BY worker_id %s
                """.formatted(dialect.shareLock()), Map.of("workers", expected), String.class);
        return expected.equals(Set.copyOf(actual));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String workerId, Kind kind, String targetKey, Path path) {
        if (!path.isAbsolute() || !path.equals(path.normalize())) {
            throw new IllegalArgumentException("Cleanup requires an absolute normalized path");
        }
        String conflict = dialect == RuntimePersistenceDialect.H2
                ? "ON CONFLICT DO NOTHING" : "ON CONFLICT (worker_id, target_kind, target_key) DO NOTHING";
        jdbc.update("""
                INSERT INTO workspace_cleanup_jobs (worker_id, target_kind, target_key, path)
                VALUES (:worker, :kind, :key, :path)
                %s
                """.formatted(conflict), parameters(new Job(workerId, kind, targetKey, path)));
    }

    @Override
    public List<Job> pending(String workerId, Job after, int limit) {
        var parameters = new MapSqlParameterSource("worker", workerId).addValue("limit", limit);
        var filter = "";
        if (after != null) {
            filter = "AND (target_kind, target_key) > (:kind, :key)";
            parameters.addValue("kind", after.kind().name()).addValue("key", after.targetKey());
        }
        return jdbc.query("""
                SELECT worker_id, target_kind, target_key, path FROM workspace_cleanup_jobs
                WHERE worker_id = :worker %s
                ORDER BY target_kind, target_key LIMIT :limit
                """.formatted(filter), parameters, WorkspaceCleanupQueueImpl::row);
    }

    @Override
    public List<WorkspaceCleanupQueueStatus> diagnostics() {
        record Group(String workerId, String kind) {}
        class Counts {
            long pending;
            long failed;
            long unknownAge;
            Instant oldest;
            final List<String> errors = new ArrayList<>();
        }
        var groups = new LinkedHashMap<Group, Counts>();
        jdbc.query("""
                SELECT worker_id, target_kind, last_error, COUNT(*) AS pending,
                    COUNT(*) - COUNT(enqueued_at) AS unknown_age, MIN(enqueued_at) AS oldest
                FROM workspace_cleanup_jobs
                GROUP BY worker_id, target_kind, last_error
                ORDER BY worker_id, target_kind, last_error
                """, Map.of(), rs -> {
            var group = new Group(rs.getString("worker_id"), rs.getString("target_kind"));
            var counts = groups.computeIfAbsent(group, ignored -> new Counts());
            long pending = rs.getLong("pending");
            counts.pending += pending;
            counts.unknownAge += rs.getLong("unknown_age");
            String error = rs.getString("last_error");
            if (error != null) {
                counts.failed += pending;
                counts.errors.add(error);
            }
            OffsetDateTime oldest = rs.getObject("oldest", OffsetDateTime.class);
            if (oldest != null && (counts.oldest == null || oldest.toInstant().isBefore(counts.oldest))) {
                counts.oldest = oldest.toInstant();
            }
        });
        return groups.entrySet().stream().map(entry -> {
            var key = entry.getKey();
            var counts = entry.getValue();
            return new WorkspaceCleanupQueueStatus(key.workerId(), key.kind(), counts.pending, counts.failed,
                    counts.unknownAge, counts.oldest, List.copyOf(counts.errors));
        }).toList();
    }

    @Override
    public Optional<Job> find(Job key) {
        return jdbc.query("""
                SELECT worker_id, target_kind, target_key, path FROM workspace_cleanup_jobs
                WHERE worker_id = :worker AND target_kind = :kind AND target_key = :key
                """, parameters(key), WorkspaceCleanupQueueImpl::row).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(Job job) {
        jdbc.update("""
                DELETE FROM workspace_cleanup_jobs
                WHERE worker_id = :worker AND target_kind = :kind AND target_key = :key AND path = :path
                """, parameters(job));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordError(Job job, String reason) {
        jdbc.update("""
                UPDATE workspace_cleanup_jobs SET last_error = :error
                WHERE worker_id = :worker AND target_kind = :kind AND target_key = :key AND path = :path
                """, parameters(job).addValue("error", reason));
    }

    private static MapSqlParameterSource parameters(Job job) {
        return new MapSqlParameterSource("worker", job.workerId()).addValue("kind", job.kind().name())
                .addValue("key", job.targetKey()).addValue("path", job.path().toString());
    }

    private static Job row(ResultSet rs, int ignored) throws SQLException {
        return new Job(rs.getString("worker_id"), Kind.valueOf(rs.getString("target_kind")),
                rs.getString("target_key"), Path.of(rs.getString("path")));
    }
}
