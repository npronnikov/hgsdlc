package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkerEffects {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final WorkerRegistryService registry;
    private final WorkerTestControls controls;
    private final RunBranchSyncService git;
    private final AuditTxService audit;
    private final RunLockTrace locks;

    public void beforePrompt(RunEntity run, NodeExecutionEntity attempt, String sessionId) {
        controls.hit(WorkerTestControls.Point.BEFORE_ATTEMPT, run.getId());
        boolean newAttempt = attempt.getStatus() == NodeExecutionStatus.CREATED;
        transactions.executeWithoutResult(tx -> {
            lock(run, run.getStatus() == RunStatus.QUEUED ? "QUEUED" : "RUNNING");
            if (newAttempt) {
                db.update("""
                        INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line,
                            pre_attempt_sha,checkpoint_ref,pre_attempt_created_at,agent_session_id)
                        VALUES (?,?,?,?,?,'RUNNING',clock_timestamp(),?,?,?,?,?)
                        """, attempt.getId(), run.getId(), attempt.getNodeId(), attempt.getNodeKind(), attempt.getAttemptNo(),
                        attempt.getCurrentLine(), attempt.getPreAttemptSha(), attempt.getCheckpointRef(),
                        attempt.getPreAttemptCreatedAt() == null ? null : java.sql.Timestamp.from(attempt.getPreAttemptCreatedAt()), sessionId);
            } else {
                int changed = db.update("""
                        UPDATE node_executions SET agent_session_id=?, status='RUNNING', resource_version=resource_version+1
                        WHERE id=? AND run_id=? AND status IN ('RUNNING','WAITING_GATE') AND node_id=? AND agent_session_id=?
                        """, sessionId, attempt.getId(), run.getId(), run.getCurrentNodeId(), sessionId);
                if (changed != 1) throw new ConflictException("ACP attempt or saved session changed before the prompt");
            }
            if (run.getStatus() == RunStatus.QUEUED) {
                db.update("""
                        UPDATE runs SET status='RUNNING', queued_reason=null, queued_at=null, debug_new_session_pending=false,
                            run_session_id=coalesce(run_session_id,?),
                            resource_version=resource_version+1 WHERE id=?
                        """, run.getAiSessionMode() == AiSessionMode.SHARED_RUN_SESSION ? sessionId : null, run.getId());
            }
        });
        run.setStatus(RunStatus.RUNNING);
        attempt.setStatus(NodeExecutionStatus.RUNNING);
        if (newAttempt) {
            audit.appendAudit(run.getId(), attempt.getId(), null, "node_execution_started", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", attempt.getNodeId(), "node_kind", attempt.getNodeKind(), "attempt_no", attempt.getAttemptNo()));
        }
        controls.hit(WorkerTestControls.Point.BEFORE_PROMPT, run.getId());
        requireRunning(run);
    }

    public void afterPrompt(RunEntity run) {
        controls.hit(WorkerTestControls.Point.AFTER_PROMPT, run.getId());
        requireRunning(run);
    }

    public void requireRunning(RunEntity run) {
        requireCurrent(run, "RUNNING");
    }

    public void pushWorkBranch(RunEntity run, RunRepositoryWorkspace repository) {
        String ref = "refs/heads/" + repository.workBranch();
        String wanted = git.resolveHead(run, repository);
        String remote = git.readAssignedRemoteRef(run, repository, ref);
        Effect prior = db.query("SELECT id,evidence::text FROM run_effect WHERE run_id=? AND effect_kind='GIT_PUSH' AND effect_key=?",
                (rs, row) -> new Effect(rs.getObject(1, UUID.class), parse(rs.getString(2))), run.getId(), repository.alias())
                .stream().findFirst().orElse(null);
        UUID effect;
        if (prior == null) {
            String remoteBefore = remote;
            effect = transactions.execute(tx -> {
                lock(run, "WAITING_PUBLISH");
                return insertPushIntent(run, repository.alias(),
                        Map.of("ref", ref, "wanted_sha", wanted, "remote_before", remoteBefore));
            });
        } else {
            effect = prior.id();
            if (!Objects.equals(prior.evidence().path("wanted_sha").asText(), wanted)
                    || !Objects.equals(prior.evidence().path("ref").asText(), ref)) {
                throw new ConflictException("Prepared Git push differs from the saved intent");
            }
            if (!remote.equals(wanted) && !remote.equals(prior.evidence().path("remote_before").asText())) {
                throw new ConflictException("Remote ref conflicts with the saved Git push intent");
            }
        }
        if (!remote.equals(wanted)) {
            requireCurrent(run, "WAITING_PUBLISH");
            git.pushAssignedWorkBranch(run, repository, ref, wanted, remote);
            controls.hit(WorkerTestControls.Point.AFTER_PUSH, run.getId());
            remote = git.readAssignedRemoteRef(run, repository, ref);
            if (!remote.equals(wanted)) throw new ConflictException("Remote ref has not confirmed the Git push");
        }
        confirmPush(run, effect, remote);
    }

    private UUID insertPushIntent(RunEntity run, String alias, Map<String, ?> evidence) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO run_effect(id,run_id,assignment_version,effect_kind,effect_key,state,evidence)
                VALUES (?,?,?,'GIT_PUSH',?,'PERMITTED',?::jsonb)
                """, id, run.getId(), run.getAssignmentVersion(), alias, encode(evidence));
        return id;
    }

    private void confirmPush(RunEntity run, UUID id, String observedSha) {
        transactions.executeWithoutResult(tx -> {
            lock(run, "WAITING_PUBLISH");
            db.update("""
                    UPDATE run_effect SET state='CONFIRMED',evidence=evidence || ?::jsonb,updated_at=clock_timestamp()
                    WHERE id=? AND run_id=? AND assignment_version=?
                    """, encode(Map.of("observed_sha", observedSha)), id, run.getId(), run.getAssignmentVersion());
        });
    }

    private void lock(RunEntity run, String status) {
        verify(run, status, " FOR UPDATE");
        locks.acquired("FOR UPDATE", "runs", run.getId());
    }

    private void requireCurrent(RunEntity run, String status) { verify(run, status, ""); }

    private void verify(RunEntity run, String status, String lock) {
        var matches = db.queryForList("""
                SELECT id FROM runs WHERE id=? AND worker_id=? AND assignment_version=? AND status=? AND current_node_id=?
                """ + lock, UUID.class, run.getId(), registry.workerId(), run.getAssignmentVersion(), status, run.getCurrentNodeId());
        if (matches.isEmpty()) throw new ConflictException("Run status, position or worker assignment changed");
    }

    private String encode(Map<String, ?> value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new IllegalArgumentException("Invalid effect evidence", failure); }
    }

    private JsonNode parse(String evidence) {
        try { return json.readTree(evidence); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Corrupt effect evidence", failure); }
    }

    private record Effect(UUID id, JsonNode evidence) {}
}
