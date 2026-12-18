package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Sample;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Worker;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.WorkerLoad;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class WorkerMetricSampleRepositoryImpl implements ServerMetricStore {
    private static final RowMapper<Sample> SAMPLE = (row, index) -> new Sample(
            row.getObject("captured_at", OffsetDateTime.class).toInstant(),
            row.getObject("cpu_percent", Double.class), row.getLong("mem_used_bytes"),
            row.getLong("mem_total_bytes"), row.getObject("incarnation_id", UUID.class));

    private static final String WORKER_QUERY = """
            SELECT worker_id, incarnation_id, state, workspace_root, settings_applied_revision,
                last_heartbeat_at, schedule_leader,
                CASE WHEN operator_shutdown_completed_at IS NOT NULL THEN 'STOPPED'
                     WHEN operator_shutdown_requested_at IS NOT NULL THEN 'STOPPING' END AS shutdown_state,
                state IN ('READY', 'DRAINING') AND last_heartbeat_at > ? AS online
            FROM run_workers
            """;
    private static final RowMapper<Worker> WORKER = (row, index) -> {
        var state = row.getString("state");
        boolean ready = "READY".equals(state);
        boolean online = row.getBoolean("online");
        return new Worker(row.getString("worker_id"), row.getObject("incarnation_id", UUID.class), online,
                ready && !online ? "UNREACHABLE" : state, row.getString("shutdown_state"), row.getString("workspace_root"),
                row.getLong("settings_applied_revision"), row.getObject("last_heartbeat_at", OffsetDateTime.class).toInstant(),
                ready && online && row.getBoolean("schedule_leader"));
    };

    private final JdbcTemplate jdbc;
    private final WorkerMetricBindings bindings;

    public WorkerMetricSampleRepositoryImpl(JdbcTemplate jdbc, WorkerMetricBindings bindings) {
        this.jdbc = jdbc;
        this.bindings = bindings;
    }

    @Override
    public boolean workerScoped() {
        return true;
    }

    @Override
    public MetricSample save(MetricSample sample) {
        var worker = bindings.localOwner().orElse(null);
        if (worker == null) {
            return sample;
        }
        Instant capturedAt = bindings.lockSampleOwner(worker).orElse(null);
        if (capturedAt == null) return sample;
        jdbc.update("""
                INSERT INTO worker_metric_samples (
                    id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, worker_id, incarnation_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, sample.id(), capturedAt.atOffset(ZoneOffset.UTC), sample.cpuPercent(), sample.memUsedBytes(),
                sample.memTotalBytes(), worker.workerId(), worker.incarnationId());
        return new MetricSample(sample.id(), capturedAt, sample.cpuPercent(),
                sample.memUsedBytes(), sample.memTotalBytes());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ServerMetricHistory findHistory(String workerId, Instant from, Instant to, int limit) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
            throw new ValidationException("worker_id must contain between 1 and 160 characters");
        }
        var now = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", OffsetDateTime.class);
        var end = to.isAfter(now.toInstant()) ? now : to.atOffset(ZoneOffset.UTC);
        var latest = jdbc.query("""
                SELECT captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, incarnation_id
                FROM worker_metric_samples WHERE worker_id = ? AND captured_at <= ?
                ORDER BY captured_at DESC, id DESC LIMIT 1
                """, SAMPLE, workerId, now).stream().findFirst().orElse(null);
        if (end.toInstant().isBefore(from)) {
            return new ServerMetricHistory(workerId, List.of(), latest);
        }

        var start = from.atOffset(ZoneOffset.UTC);
        var samples = jdbc.query("""
                SELECT captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, incarnation_id
                FROM worker_metric_samples WHERE worker_id = ? AND captured_at BETWEEN ? AND ?
                ORDER BY captured_at, id LIMIT ?
                """, SAMPLE, workerId, start, end, limit + 1);
        if (samples.size() <= limit) {
            return new ServerMetricHistory(workerId, samples, latest);
        }

        // Spread the buckets over the entire requested window, including the boundary at 'to'.
        var fromEpoch = from.getEpochSecond() + from.getNano() / 1_000_000_000.0;
        var widthSeconds = Duration.between(from, to).toNanos() / 1_000_000_000.0;
        samples = jdbc.query("""
                SELECT max(captured_at) AS captured_at, avg(cpu_percent) AS cpu_percent,
                    CAST(avg(mem_used_bytes) AS bigint) AS mem_used_bytes,
                    CAST(avg(mem_total_bytes) AS bigint) AS mem_total_bytes,
                    CASE WHEN min(CAST(incarnation_id AS varchar)) = max(CAST(incarnation_id AS varchar))
                        THEN CAST(min(CAST(incarnation_id AS varchar)) AS uuid) END AS incarnation_id
                FROM (
                    SELECT captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, incarnation_id,
                        LEAST(? - 1, FLOOR((EXTRACT(EPOCH FROM captured_at) - ?) * ? / ?)) AS bucket
                    FROM worker_metric_samples WHERE worker_id = ? AND captured_at BETWEEN ? AND ?
                ) AS buckets GROUP BY bucket ORDER BY bucket
                """, SAMPLE, limit, fromEpoch, limit, widthSeconds, workerId, start, end);
        return new ServerMetricHistory(workerId, samples, latest);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Worker> findWorkers() {
        return jdbc.query(WORKER_QUERY + " WHERE worker_id <> ? ORDER BY worker_id", WORKER, heartbeatCutoff(),
                bindings.legacyHistoryOwner()).stream().map(bindings::withRecovery).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Worker> findWorker(String workerId) {
        if (bindings.legacyHistoryOwner().equals(workerId)) {
            return Optional.empty();
        }
        return jdbc.query(WORKER_QUERY + " WHERE worker_id = ?", WORKER, heartbeatCutoff(), workerId)
                .stream().findFirst().map(bindings::withRecovery);
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkerLoad> findWorkerLoads() {
        return jdbc.query("""
                SELECT w.worker_id, w.capacity,
                    (SELECT count(*) FROM runs r WHERE r.worker_id = w.worker_id AND r.status = 'RUNNING') AS running
                FROM run_workers w
                WHERE w.worker_id <> ?
                """, (row, index) -> new WorkerLoad(row.getString("worker_id"), 0,
                        row.getLong("running"), row.getInt("capacity")), bindings.legacyHistoryOwner());
    }

    private OffsetDateTime heartbeatCutoff() {
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        return now.minus(bindings.heartbeatTimeout());
    }

    @Override
    public int deleteExpired(Instant now, int retentionDays, int limit) {
        if (!bindings.lockRetentionLeader()) {
            return 0;
        }
        return deleteExpiredForScheduler(now, retentionDays, limit);
    }

    @Override
    public int deleteExpiredForScheduler(Instant now, int retentionDays, int limit) {
        var databaseNow = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        return jdbc.update("""
                DELETE FROM worker_metric_samples WHERE id IN (
                    SELECT id FROM worker_metric_samples WHERE captured_at < ? ORDER BY captured_at LIMIT ?
                )
                """, databaseNow.minusDays(retentionDays), limit);
    }
}
