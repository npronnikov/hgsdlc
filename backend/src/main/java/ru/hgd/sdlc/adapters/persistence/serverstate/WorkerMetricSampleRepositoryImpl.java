package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Supplier;

public class WorkerMetricSampleRepositoryImpl extends ServerMetricSampleRepositoryImpl {
    private final JdbcTemplate jdbc;
    private final Supplier<Identity> localWorker;

    public WorkerMetricSampleRepositoryImpl(ServerMetricSampleJpaRepository repository, JdbcTemplate jdbc,
            Supplier<Identity> localWorker) {
        super(repository);
        this.jdbc = jdbc;
        this.localWorker = localWorker;
    }

    @Override
    public ServerMetricSampleEntity save(ServerMetricSampleEntity sample) {
        var worker = lockCurrentWorker();
        if (worker != null) {
            jdbc.update("""
                    INSERT INTO worker_metric_samples (
                        id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes, worker_id, incarnation_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, sample.getId(), sample.getCapturedAt().atOffset(ZoneOffset.UTC), sample.getCpuPercent(),
                    sample.getMemUsedBytes(), sample.getMemTotalBytes(), worker.workerId(), worker.incarnationId());
        }
        return sample;
    }

    @Override
    public int deleteByCapturedAtBefore(Instant capturedAt, int limit) {
        var worker = lockCurrentWorker();
        if (worker == null) {
            return 0;
        }
        return jdbc.update("""
                DELETE FROM worker_metric_samples WHERE id IN (
                    SELECT id FROM worker_metric_samples
                    WHERE worker_id = ? AND captured_at < ? ORDER BY captured_at LIMIT ?
                )
                """, worker.workerId(), capturedAt.atOffset(ZoneOffset.UTC), limit);
    }

    private Identity lockCurrentWorker() {
        var worker = localWorker.get();
        if (worker == null) {
            return null;
        }
        var registration = jdbc.queryForList("""
                SELECT incarnation_id FROM run_workers
                WHERE worker_id = ? AND incarnation_id = ? AND state IN ('READY', 'DRAINING')
                FOR UPDATE
                """, UUID.class, worker.workerId(), worker.incarnationId());
        return registration.isEmpty() ? null : worker;
    }
}
