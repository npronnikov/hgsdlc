package ru.hgd.sdlc.worker.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.worker.application.port.out.RunRepositoryPort;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.infrastructure.LabFixturesAdapter;

@Repository
public class RunRepositoryAdapter implements RunRepositoryPort {
    private static final String ACTIVE_PROJECT_STATUS = "status NOT IN ('WAITING_PROJECT','COMPLETED','CANCELLED','FAILED')";
    private static final String SELECT_RUN = """
            SELECT r.*, COALESCE((
                SELECT bool_and(rr.base_sha IS NOT NULL)
                FROM lab_runtime.run_repositories rr WHERE rr.run_id=r.id
            ),false) AS workspace_ready
            FROM lab_runtime.runs r
            """;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public RunRepositoryAdapter(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public LabRunEntity get(UUID id) { return read(id, false); }
    @Override
    public LabRunEntity lock(UUID id) { return read(id, true); }

    private LabRunEntity read(UUID id, boolean lock) {
        return jdbc.query(SELECT_RUN + "WHERE r.id=?" + (lock ? " FOR UPDATE OF r" : ""),
                RunRepositoryAdapter::map, id).stream().findFirst().orElseThrow(() -> LabException.missing("Run not found"));
    }

    @Override
    public List<LabRunEntity> recent(UUID projectId, String createdBy, String status, String search, int limit, long offset) {
        return jdbc.query(SELECT_RUN + """
                WHERE (?::uuid IS NULL OR project_id=?)
                  AND (?::text IS NULL OR created_by=?)
                  AND (?::text IS NULL OR status=?)
                  AND (?::text IS NULL OR strpos(lower(feature), lower(?)) > 0)
                ORDER BY created_at DESC,id LIMIT ? OFFSET ?
                """, RunRepositoryAdapter::map, projectId, projectId, createdBy, createdBy, status, status,
                search, search, limit, offset);
    }

    @Override
    public List<QueueEntry> queue(String worker, QueueEntry after) {
        String sql = """
                SELECT id,queued_at FROM lab_runtime.runs WHERE worker_id=?
                AND status IN ('CREATED','QUEUED','WAITING_PUBLISH')
                """;
        if (after == null) {
            return jdbc.query(sql + " ORDER BY queued_at,id LIMIT 64", RunRepositoryAdapter::queueEntry, worker);
        }
        return jdbc.query(sql + " AND (queued_at,id)>(?,?) ORDER BY queued_at,id LIMIT 64",
                RunRepositoryAdapter::queueEntry, worker, after.queuedAt(), after.id());
    }

    @Override
    public List<UUID> ids(String worker, LabRunEntity.Status status) {
        return jdbc.queryForList("SELECT id FROM lab_runtime.runs WHERE worker_id=? AND status=? ORDER BY queued_at,id",
                UUID.class, worker, status.name());
    }

    @Override
    public List<UUID> abandonedCreated(long staleMs) {
        return jdbc.queryForList("""
                SELECT r.id FROM lab_runtime.runs r JOIN lab_runtime.run_workers w USING(worker_id)
                WHERE r.status='CREATED' AND w.heartbeat_at <= clock_timestamp() - (? * interval '1 millisecond')
                ORDER BY r.queued_at,r.id LIMIT 64
                """, UUID.class, staleMs);
    }

    @Override
    public boolean matches(LabRunEntity run, Assignment expected) {
        return run.workerId() != null && run.workerId().equals(expected.workerId()) && run.assignmentVersion() == expected.version();
    }

    @Override
    public boolean lockProject(UUID id) {
        return jdbc.query("SELECT parallel_allowed FROM lab_runtime.projects WHERE id=? FOR UPDATE",
                (row, index) -> row.getBoolean(1), id).stream().findFirst()
                .orElseThrow(() -> LabException.missing("Project not found"));
    }

    @Override
    public boolean activeInProject(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM lab_runtime.runs WHERE project_id=? AND %s)
                """.formatted(ACTIVE_PROJECT_STATUS), Boolean.class, id));
    }

    @Override
    public List<UUID> projectsWithReadyWaiters() {
        return jdbc.queryForList("""
                SELECT p.id FROM lab_runtime.projects p JOIN LATERAL (
                    SELECT id,queued_at FROM lab_runtime.runs WHERE project_id=p.id AND status='WAITING_PROJECT'
                    ORDER BY queued_at,id LIMIT 1
                ) first_waiter ON true
                WHERE p.parallel_allowed OR NOT EXISTS (
                    SELECT 1 FROM lab_runtime.runs WHERE project_id=p.id AND %s
                )
                ORDER BY first_waiter.queued_at,first_waiter.id LIMIT 64
                """.formatted(ACTIVE_PROJECT_STATUS), UUID.class);
    }

    @Override
    public Optional<UUID> firstProjectWaiter(UUID project) {
        return jdbc.queryForList("""
                SELECT id FROM lab_runtime.runs WHERE project_id=? AND status='WAITING_PROJECT'
                ORDER BY queued_at,id LIMIT 1
                """, UUID.class, project).stream().findFirst();
    }

    @Override
    public void saveNewRun(UUID id, CreateRequest request, String owner, String workerId, UUID incarnation) {
        CreateRunCommand command = request.command();
        insert(id, command, owner, request.actor(), request.receivedAt());
        LabFixturesAdapter.ALIASES.forEach(alias -> addRepository(id, alias, LabFixturesAdapter.SOURCE_REF));
        eventAt(id, workerId, incarnation, "CREATE_REQUEST_RECEIVED", request.actor(), request.receivedAt());
        eventAt(id, workerId, incarnation, "CREATE_RUN_COMMAND_VALIDATED", "CreateRunCommand", request.validatedAt());
    }

    private void insert(UUID id, CreateRunCommand command, String owner, String actor, Instant receivedAt) {
        boolean assigned = owner != null;
        jdbc.update("""
                    INSERT INTO lab_runtime.runs(id,project_id,worker_id,assignment_version,status,session_mode,feature,
                                                 flow_canonical_name,created_by,created_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, id, command.projectId(), owner, assigned ? 1 : 0, assigned ? "CREATED" : "WAITING_PROJECT",
                    command.sessionMode().name(), command.feature(), command.flow().canonicalName(), actor, Timestamp.from(receivedAt));
    }

    @Override
    public boolean admitWaiting(UUID id, String owner) {
        return jdbc.update("""
                UPDATE lab_runtime.runs SET status='CREATED',worker_id=?,assignment_version=1,queued_at=clock_timestamp()
                WHERE id=? AND status='WAITING_PROJECT'
                """, owner, id) == 1;
    }

    private void addRepository(UUID id, String alias, String sourceRef) {
        jdbc.update("INSERT INTO lab_runtime.run_repositories(run_id,alias,source_ref) VALUES (?,?,?)", id, alias, sourceRef);
    }

    @Override
    public void pinBase(UUID id, String alias, String sha) {
        jdbc.update("""
                    UPDATE lab_runtime.run_repositories SET base_sha=? WHERE run_id=? AND alias=?
                    """, sha, id, alias);
    }

    @Override
    public void stopping(UUID id) {
        jdbc.update("UPDATE lab_runtime.runs SET status='STOPPING' WHERE id=?", id);
    }

    @Override
    public void enqueueGate(UUID id) {
        jdbc.update("""
                    UPDATE lab_runtime.runs SET status='QUEUED',queued_at=clock_timestamp() WHERE id=?
                    """, id);
    }

    @Override
    public void enqueueRetry(UUID id) {
        jdbc.update("""
                        UPDATE lab_runtime.runs SET status='QUEUED',retry_of=active_attempt,active_attempt=NULL,
                        error=NULL,queued_at=clock_timestamp() WHERE id=?
                        """, id);
    }

    @Override
    public void enqueuePublication(UUID id) {
        jdbc.update("""
                        UPDATE lab_runtime.runs SET status='WAITING_PUBLISH',error=NULL,queued_at=clock_timestamp()
                        WHERE id=?
                        """, id);
    }

    @Override
    public void markReady(UUID id) {
        jdbc.update("""
                UPDATE lab_runtime.runs SET status='QUEUED',queued_at=clock_timestamp()
                WHERE id=?
                """, id);
    }

    @Override
    public void applyContinuation(UUID id, String context, LabRunEntity.Position position) {
        jdbc.update("""
                UPDATE lab_runtime.runs SET gate_id=NULL,context=?,position=? WHERE id=?
                """, context, position.name(), id);
    }

    @Override
    public void createAttempt(LabRunEntity run, UUID attempt, UUID tick, UUID session) {
        jdbc.update("""
                    INSERT INTO lab_runtime.node_executions(id,run_id,position,tick_id,session_id,retry_of,status)
                    VALUES (?,?,?,?,?,?,'RUNNING')
                    """, attempt, run.id(), run.position().name(), tick, session, run.retryOf());
    }

    @Override
    public void resumeAttempt(UUID attempt, UUID tick) {
        jdbc.update("""
                    UPDATE lab_runtime.node_executions SET status='RUNNING',tick_id=? WHERE id=?
                    """, tick, attempt);
    }

    @Override
    public void markRunning(UUID id, UUID attempt, UUID sharedSession) {
        jdbc.update("""
                UPDATE lab_runtime.runs SET status='RUNNING',active_attempt=?,shared_session=?,retry_of=NULL WHERE id=?
                """, attempt, sharedSession, id);
    }

    @Override
    public boolean hasPermit(UUID attempt, UUID tick) {
        return !jdbc.queryForList("SELECT id FROM lab_runtime.node_executions WHERE id=? AND tick_id=?", attempt, tick).isEmpty();
    }

    @Override
    public void setAttemptState(UUID attempt, String status) {
        if (attempt == null) return;
        jdbc.update("UPDATE lab_runtime.node_executions SET status=? WHERE id=?", status, attempt);
    }

    @Override
    public void advanceToAdjacentAi(UUID id) {
        jdbc.update("UPDATE lab_runtime.runs SET position='AI_FOLLOWUP',active_attempt=NULL WHERE id=?", id);
    }

    @Override
    public void markWaitingPublish(UUID id) {
        jdbc.update("""
                    UPDATE lab_runtime.runs SET status='WAITING_PUBLISH',position='PUBLISH',
                    active_attempt=NULL,queued_at=clock_timestamp() WHERE id=?
                    """, id);
    }

    @Override
    public void markWaitingGate(UUID id, UUID gate, UUID attempt) {
        jdbc.update("UPDATE lab_runtime.runs SET status='WAITING_GATE',gate_id=?,active_attempt=? WHERE id=?", gate, attempt, id);
    }

    @Override
    public boolean authorizeEffect(UUID id, String alias, String wanted, String previous) {
        return jdbc.update("""
                INSERT INTO lab_runtime.run_effect(run_id,effect_key,wanted_sha,previous_sha,state)
                VALUES (?,?,?,?,'PERMITTED') ON CONFLICT DO NOTHING
                """, id, alias, wanted, previous) == 1;
    }

    @Override
    public void confirmEffect(UUID id, String alias) {
        jdbc.update("UPDATE lab_runtime.run_effect SET state='CONFIRMED' WHERE run_id=? AND effect_key=?", id, alias);
    }

    @Override
    public boolean allEffectsConfirmed(UUID id) {
        return jdbc.queryForList("""
                SELECT b.alias FROM lab_runtime.run_repositories b LEFT JOIN lab_runtime.run_effect e
                ON e.run_id=b.run_id AND e.effect_key=b.alias
                WHERE b.run_id=? AND e.state IS DISTINCT FROM 'CONFIRMED'
                """, id).isEmpty();
    }

    @Override
    public void complete(UUID id) {
        jdbc.update("UPDATE lab_runtime.runs SET status='COMPLETED' WHERE id=?", id);
    }

    @Override
    public void setOutcome(UUID id, LabRunEntity.Status status, String error) {
        jdbc.update("UPDATE lab_runtime.runs SET status=?,error=? WHERE id=?", status.name(), error, id);
    }

    @Override
    public void cancel(UUID id) {
        jdbc.update("UPDATE lab_runtime.runs SET status='CANCELLED' WHERE id=?", id);
    }

    @Override
    public void cancelWaiting(UUID id) {
        jdbc.update("UPDATE lab_runtime.runs SET status='CANCELLED' WHERE id=?", id);
    }

    @Override
    public void transfer(UUID id, String owner) {
        jdbc.update("""
                UPDATE lab_runtime.runs SET worker_id=?,assignment_version=assignment_version+1 WHERE id=?
                """, owner, id);
    }

    @Override
    public UUID session(UUID attempt) {
        return jdbc.queryForObject("SELECT session_id FROM lab_runtime.node_executions WHERE id=?", UUID.class, attempt);
    }

    @Override
    public List<RepositorySource> repositorySources(UUID id) {
        return jdbc.query("SELECT alias,source_ref,base_sha FROM lab_runtime.run_repositories WHERE run_id=? ORDER BY alias",
                (row, index) -> new RepositorySource(row.getString(1), row.getString(2), row.getString(3)), id);
    }

    @Override
    public LabRunEntity.Effect effect(UUID id, String alias) {
        return jdbc.query("""
                SELECT wanted_sha,previous_sha,state FROM lab_runtime.run_effect WHERE run_id=? AND effect_key=?
                """, (row, index) -> new LabRunEntity.Effect(row.getString(1), row.getString(2), row.getString(3)),
                id, alias).stream().findFirst().orElse(null);
    }

    @Override
    public void recordWorkerSelection(UUID id, WorkerSelection selection, boolean afterProjectWait, String workerId, UUID incarnation) {
        try {
            String detail = json.writeValueAsString(Map.of(
                    "owner", selection.owner(), "candidates", selection.pool().candidates(),
                    "heartbeatTimeoutMs", selection.heartbeatTimeoutMs(), "afterProjectWait", afterProjectWait));
            eventAt(id, workerId, incarnation, "WORKER_POOL_EVALUATED", detail, selection.selectedAt());
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not serialize worker selection", failure);
        }
    }

    @Override
    public void event(UUID id, String workerId, UUID incarnation, String event, String detail) {
        jdbc.update("""
                INSERT INTO lab_runtime.run_events(run_id,worker_id,incarnation_id,event,detail) VALUES (?,?,?,?,?)
                """, id, workerId, incarnation, event, detail);
    }

    private void eventAt(UUID id, String workerId, UUID incarnation, String event, String detail, Instant observedAt) {
        jdbc.update("""
                INSERT INTO lab_runtime.run_events(run_id,worker_id,incarnation_id,event,detail,at) VALUES (?,?,?,?,?,?)
                """, id, workerId, incarnation, event, detail, Timestamp.from(observedAt));
    }

    private static QueueEntry queueEntry(ResultSet rs, int index) throws SQLException {
        return new QueueEntry(rs.getObject("id", UUID.class), rs.getObject("queued_at", OffsetDateTime.class));
    }

    private static LabRunEntity map(ResultSet rs, int index) throws SQLException {
        return new LabRunEntity(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getLong("resource_version"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("worker_id"), rs.getLong("assignment_version"),
                LabRunEntity.Status.valueOf(rs.getString("status")), LabRunEntity.Position.valueOf(rs.getString("position")),
                LabRunEntity.SessionMode.valueOf(rs.getString("session_mode")), rs.getString("feature"),
                LabRunEntity.Flow.fromCanonicalName(rs.getString("flow_canonical_name")),
                rs.getBoolean("workspace_ready"), rs.getObject("active_attempt", UUID.class),
                rs.getObject("shared_session", UUID.class), rs.getObject("gate_id", UUID.class),
                rs.getString("context"),
                rs.getObject("retry_of", UUID.class), rs.getString("error"));
    }
}
