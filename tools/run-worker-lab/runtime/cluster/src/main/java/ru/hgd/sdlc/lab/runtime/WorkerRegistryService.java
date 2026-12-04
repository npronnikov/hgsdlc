package ru.hgd.sdlc.lab.runtime;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
public class WorkerRegistryService {
    private static final String FRESH = "w.ready AND w.heartbeat_at > clock_timestamp() - (? * interval '1 millisecond')";
    private static final String LOCK_WORKERS = "SELECT worker_id FROM run_workers ORDER BY worker_id FOR UPDATE";
    private static final String LOCK_SCHEDULE_LEADERSHIP = "SELECT pg_advisory_xact_lock(386540, 2)";

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final RunLockTrace locks;
    private final String workerId;
    private final Path workspace;
    private final long staleMs;
    private final ThreadPoolTaskExecutor executor;
    private final ExternalGateProperties externalGates;
    private final UUID incarnation = UUID.randomUUID();
    private final FileChannel lease;
    private volatile String endpoint;
    private volatile boolean ready;

    public WorkerRegistryService(JdbcTemplate db, TransactionTemplate transactions, RunLockTrace locks,
                                 ExternalGateProperties externalGates,
                                 @Qualifier("applicationTaskExecutor") ThreadPoolTaskExecutor executor,
                                 @Value("${lab.worker.id}") String workerId,
                                 @Value("${lab.worker.workspace}") Path workspace,
                                 @Value("${runtime.worker.heartbeat-stale-after:${lab.worker.stale-ms:120s}}")
                                 Duration heartbeatStaleAfter) throws IOException {
        this.db = db;
        this.transactions = transactions;
        this.locks = locks;
        this.workerId = workerId;
        this.workspace = Files.createDirectories(workspace).toRealPath();
        this.staleMs = heartbeatStaleAfter.toMillis();
        this.executor = executor;
        this.externalGates = externalGates;
        lease = FileChannel.open(this.workspace.resolve(".worker-lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        if (lease.tryLock() == null) {
            lease.close();
            throw new IllegalStateException("Workspace already has a live JVM: " + this.workspace);
        }
    }

    @EventListener
    public void rememberAddress(WebServerInitializedEvent event) {
        endpoint = "http://127.0.0.1:" + event.getWebServer().getPort();
        if (externalGates.getPublicBaseUrl().isBlank()) externalGates.setPublicBaseUrl(endpoint);
    }

    void register() {
        int registered = db.update("""
                INSERT INTO run_workers(worker_id, incarnation_id, endpoint, workspace_root, capacity, ready, heartbeat_at)
                VALUES (?, ?, ?, ?, ?, false, clock_timestamp())
                ON CONFLICT(worker_id) DO UPDATE SET incarnation_id=excluded.incarnation_id,
                    endpoint=excluded.endpoint, workspace_root=excluded.workspace_root, capacity=excluded.capacity,
                    executor_active=0, executor_threads=0, executor_queued=0, executor_completed=0,
                    ready=false, schedule_leader=false, registered_at=clock_timestamp(), heartbeat_at=clock_timestamp()
                WHERE run_workers.workspace_root=excluded.workspace_root
                """, workerId, incarnation, endpoint, workspace.toString(), executor.getMaxPoolSize());
        if (registered != 1) throw new ConflictException("Worker identity is already registered for another workspace");
    }

    void ready() {
        ready = true;
        if (heartbeat()) claimScheduleLeadership();
    }

    boolean heartbeat() {
        boolean available = ready;
        var pool = executor.getThreadPoolExecutor();
        return db.update("""
                UPDATE run_workers SET heartbeat_at=clock_timestamp(), ready=?, capacity=?,
                    executor_active=?, executor_threads=?, executor_queued=?, executor_completed=?,
                    schedule_leader=schedule_leader AND ?
                WHERE worker_id=? AND incarnation_id=?
                """, available, pool.getMaximumPoolSize(), pool.getActiveCount(), pool.getPoolSize(),
                pool.getQueue().size(), pool.getCompletedTaskCount(), available, workerId, incarnation) == 1 && available;
    }

    @PreDestroy
    void close() throws IOException {
        ready = false;
        try {
            if (endpoint != null) heartbeat();
        } finally {
            lease.close();
        }
    }

    public String workerId() { return workerId; }
    public UUID incarnation() { return incarnation; }
    public boolean isReady() { return ready; }

    boolean isRegisteredReady() {
        return ready && Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM run_workers WHERE worker_id=? AND incarnation_id=? AND ready)
                """, Boolean.class, workerId, incarnation));
    }

    public boolean hasReadyWorkers() {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM run_workers w WHERE " + FRESH + ")",
                Boolean.class, staleMs));
    }

    public boolean claimScheduleLeadership() {
        if (!ready) return false;
        return Boolean.TRUE.equals(transactions.execute(status -> {
            db.execute(LOCK_SCHEDULE_LEADERSHIP);
            db.update("UPDATE run_workers w SET schedule_leader=false WHERE schedule_leader AND NOT (" + FRESH + ")", staleMs);
            db.update("""
                    UPDATE run_workers w SET schedule_leader=true
                    WHERE worker_id=? AND incarnation_id=? AND %s
                        AND NOT EXISTS (SELECT 1 FROM run_workers WHERE schedule_leader)
                    """.formatted(FRESH), workerId, incarnation, staleMs);
            return isScheduleLeader();
        }));
    }

    /** Holds the election lock until the calling calendar transaction ends. */
    public boolean lockScheduleLeadership() {
        db.execute(LOCK_SCHEDULE_LEADERSHIP);
        locks.acquired("ADVISORY XACT LOCK", "schedule_leader", "386540, 2");
        return isScheduleLeader();
    }

    private boolean isScheduleLeader() {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM run_workers w
                    WHERE worker_id=? AND incarnation_id=? AND schedule_leader AND %s)
                """.formatted(FRESH), Boolean.class, workerId, incarnation, staleMs));
    }

    /** Called after the project's creation guard acquired the project row. */
    public void assign(RunEntity run) {
        lockWorkers();
        Candidate owner = choose();
        run.setWorkerId(owner.id());
        run.setAssignmentVersion(1);
        run.setWorkspaceRoot(assignmentPath(owner, run.getId(), 1));
        trace(run.getId(), "assigned", "ready=true, heartbeat within " + staleMs + " ms; ORDER BY queue length, worker_id; "
                + "worker_id=" + owner.id() + ", queue_length=" + owner.depth() + ", assignment_version=1");
    }

    private Candidate choose() {
        return db.query("""
                SELECT w.worker_id, w.workspace_root,
                    (SELECT count(*) FROM runs r WHERE r.worker_id=w.worker_id
                     AND (r.status IN ('CREATED','QUEUED') OR
                          (r.status='WAITING_PUBLISH' AND r.publish_status='PENDING'))) AS depth
                FROM run_workers w WHERE %s
                ORDER BY depth, w.worker_id LIMIT 1
                """.formatted(FRESH), (rs, row) -> new Candidate(rs.getString(1), Path.of(rs.getString(2)), rs.getLong(3)), staleMs)
                .stream().findFirst().orElseThrow(() -> new ConflictException("No ready worker"));
    }

    List<UUID> expiredAssignments() {
        return db.queryForList("""
                SELECT r.id FROM runs r JOIN run_workers w ON w.worker_id=r.worker_id
                WHERE r.status='CREATED' AND NOT (%s) ORDER BY r.created_at LIMIT 32
                """.formatted(FRESH), UUID.class, staleMs);
    }

    boolean reassignCreated(UUID id) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var projects = db.queryForList("SELECT p.id FROM projects p JOIN runs r ON r.project_id=p.id WHERE r.id=? FOR UPDATE OF p",
                    UUID.class, id);
            if (!projects.isEmpty()) locks.acquired("FOR UPDATE", "projects", projects.getFirst());
            lockWorkers();
            var stale = db.query("""
                    SELECT r.assignment_version FROM runs r JOIN run_workers w ON w.worker_id=r.worker_id
                    WHERE r.id=? AND r.status='CREATED' AND NOT (%s) FOR UPDATE OF r
                    """.formatted(FRESH), (rs, row) -> rs.getLong(1), id, staleMs);
            if (stale.isEmpty()) return false;
            locks.acquired("FOR UPDATE", "runs", id);
            if (!hasReadyWorkers()) return false;
            long nextVersion = stale.getFirst() + 1;
            Candidate owner = choose();
            int changed = db.update("""
                    UPDATE runs SET worker_id=?, assignment_version=?, workspace_root=?, resource_version=resource_version+1
                    WHERE id=? AND status='CREATED' AND assignment_version=?
                    """, owner.id(), nextVersion, assignmentPath(owner, id, nextVersion), id, nextVersion - 1);
            if (changed == 1) trace(id, "reassigned", "CREATED and stale owner; assignment_version advanced to " + nextVersion);
            return changed == 1;
        }));
    }

    private void lockWorkers() {
        var workers = db.queryForList(LOCK_WORKERS, String.class);
        if (!workers.isEmpty()) locks.acquired("FOR UPDATE", "run_workers", String.join(", ", workers));
    }

    public void trace(UUID runId, String event, String condition) {
        db.update("INSERT INTO run_worker_trace(run_id,worker_id,event,condition) VALUES (?,?,?,?)",
                runId, workerId, event, condition);
    }

    void traceExistingRun(UUID runId, String event, String condition) {
        // A delayed wake can outlast the Run. Hold the Run row until the trace is written.
        db.update("""
                INSERT INTO run_worker_trace(run_id,worker_id,event,condition)
                SELECT id, ?, ?, ? FROM runs WHERE id=? FOR KEY SHARE
                """, workerId, event, condition, runId);
    }

    private String assignmentPath(Candidate owner, UUID runId, long version) {
        return owner.workspace().resolve(runId.toString()).resolve("assignment-" + version).toString();
    }

    private record Candidate(String id, Path workspace, long depth) {}
}
