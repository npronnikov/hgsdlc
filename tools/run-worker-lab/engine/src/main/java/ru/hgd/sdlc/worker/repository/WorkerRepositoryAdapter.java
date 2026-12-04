package ru.hgd.sdlc.worker.repository;

import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.worker.application.port.out.WorkerRepositoryPort;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.WorkerInstance;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Binding;
import ru.hgd.sdlc.worker.domain.WorkerPool;
import ru.hgd.sdlc.worker.domain.WorkerPool.Candidate;

@Repository
public class WorkerRepositoryAdapter implements WorkerRepositoryPort {
    private final JdbcTemplate jdbc;

    public WorkerRepositoryAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void register(WorkerInstance self, UUID volumeId, int capacity) {
        int count = jdbc.update("""
                INSERT INTO lab_runtime.run_workers(worker_id,incarnation_id,advertised_url,volume_id,status,capacity)
                VALUES (?,?,?,?,'STARTING',?)
                ON CONFLICT (worker_id) DO UPDATE SET
                    incarnation_id=excluded.incarnation_id,advertised_url=excluded.advertised_url,
                    capacity=excluded.capacity,status='STARTING',heartbeat_at=clock_timestamp()
                WHERE run_workers.volume_id=excluded.volume_id
                """, self.id(), self.incarnation(), self.url().toString(), volumeId, capacity);
        if (count != 1) {
            throw new IllegalStateException("Worker identity belongs to a different volume");
        }
    }

    @Override
    public boolean heartbeat(WorkerInstance worker, int capacity, String status) {
        return jdbc.update("""
                UPDATE lab_runtime.run_workers SET status=?,capacity=?,heartbeat_at=clock_timestamp()
                WHERE worker_id=? AND incarnation_id=?
                """, status, capacity, worker.id(), worker.incarnation()) == 1;
    }

    @Override
    public boolean lockIncarnation(WorkerInstance worker) {
        return jdbc.query("SELECT incarnation_id FROM lab_runtime.run_workers WHERE worker_id=? FOR UPDATE",
                (rs, n) -> rs.getObject(1, UUID.class), worker.id()).contains(worker.incarnation());
    }

    @Override
    public void lockAll() {
        jdbc.queryForList("SELECT worker_id FROM lab_runtime.run_workers ORDER BY worker_id FOR UPDATE", String.class);
    }

    @Override
    public Optional<String> shortestQueue(long staleMs, String excluded) {
        return assignmentPool(staleMs, excluded).shortestQueue();
    }

    @Override
    public WorkerPool assignmentPool(long staleMs, String excluded) {
        return new WorkerPool(jdbc.query("""
                WITH candidates AS (
                    SELECT w.worker_id,w.status,w.capacity,count(r.id) AS queued,
                        w.heartbeat_at > statement_timestamp()-(? * interval '1 millisecond') AS heartbeat_fresh
                    FROM lab_runtime.run_workers w LEFT JOIN lab_runtime.runs r
                        ON r.worker_id=w.worker_id AND r.status IN ('CREATED','QUEUED','WAITING_PUBLISH')
                    GROUP BY w.worker_id
                )
                SELECT worker_id,status,capacity,queued,heartbeat_fresh,
                    CASE
                        WHEN worker_id = ? THEN 'EXCLUDED'
                        WHEN status <> 'READY' THEN 'STATUS'
                        WHEN capacity <= 0 THEN 'CAPACITY'
                        WHEN NOT heartbeat_fresh THEN 'HEARTBEAT'
                    END AS exclusion
                FROM candidates ORDER BY queued,worker_id
                """, (rs, n) -> new Candidate(rs.getString("worker_id"), rs.getString("status"), rs.getInt("capacity"),
                rs.getLong("queued"), rs.getBoolean("heartbeat_fresh"), rs.getString("exclusion")), staleMs, excluded));
    }

    @Override
    public boolean expired(String id, long staleMs) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT heartbeat_at <= clock_timestamp()-(? * interval '1 millisecond')
                FROM lab_runtime.run_workers WHERE worker_id=?
                """, Boolean.class, staleMs, id));
    }

    @Override
    public void observe(long staleMs) {
        jdbc.update("""
                UPDATE lab_runtime.run_workers SET status='UNREACHABLE'
                WHERE status='READY' AND heartbeat_at <= clock_timestamp()-(? * interval '1 millisecond')
                """, staleMs);
    }

    @Override
    public Binding binding(UUID id, long staleMs) {
        return jdbc.query("""
                SELECT r.worker_id,r.assignment_version,w.incarnation_id,w.advertised_url,
                       w.status='READY' AND w.heartbeat_at > clock_timestamp()-(? * interval '1 millisecond') AS live
                FROM lab_runtime.runs r JOIN lab_runtime.run_workers w USING(worker_id) WHERE r.id=?
                """, (rs, n) -> new Binding(new Assignment(rs.getString(1), rs.getObject(3, UUID.class), rs.getLong(2)),
                URI.create(rs.getString(4)), rs.getBoolean(5)), staleMs, id)
                .stream().findFirst().orElseThrow(() -> LabException.missing("Run not found"));
    }

}
