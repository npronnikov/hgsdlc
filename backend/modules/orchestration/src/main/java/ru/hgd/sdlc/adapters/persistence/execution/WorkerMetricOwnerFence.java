package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.serverstate.port.out.WorkerMetricBindings.Owner;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;

/** Orchestration's owner-registration fence for a local metric write. */
public final class WorkerMetricOwnerFence {
    private final JdbcTemplate jdbc;
    private final RuntimePersistenceDialect dialect;

    public WorkerMetricOwnerFence(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        dialect = RuntimePersistenceDialect.from(jdbc);
    }

    public Optional<Instant> lockReadyOrDraining(Owner owner, Duration timeout) {
        var heartbeat = jdbc.queryForList("""
                SELECT last_heartbeat_at FROM run_workers
                WHERE worker_id=? AND incarnation_id=? AND state IN ('READY','DRAINING')
                %s
                """.formatted(dialect.shareLock()), OffsetDateTime.class, owner.workerId(), owner.incarnationId());
        if (heartbeat.isEmpty()) return Optional.empty();
        // Read database clock after locking registration, including the time spent waiting for that lock.
        var capturedAt = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
        return heartbeat.getFirst().toInstant().isAfter(capturedAt.minus(timeout))
                ? Optional.of(capturedAt) : Optional.empty();
    }
}
