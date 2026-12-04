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
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkerEffects {
    private static final String RETRY_LINE = """
            WITH RECURSIVE retry_line(id, retry_of_execution_id) AS (
                SELECT id, retry_of_execution_id FROM node_executions WHERE id=? AND run_id=?
                UNION ALL
                SELECT n.id, n.retry_of_execution_id FROM node_executions n
                    JOIN retry_line r ON n.id=r.retry_of_execution_id
            )
            """;

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final WorkerRegistryService registry;
    private final WorkerTestControls controls;
    private final RunBranchSyncService git;
    private final AuditTxService audit;

    public UUID permitPrompt(RunEntity run, NodeExecutionEntity attempt, String sessionId, String prompt) {
        controls.hit(WorkerTestControls.Point.BEFORE_ATTEMPT, run.getId());
        boolean newAttempt = attempt.getStatus() == NodeExecutionStatus.CREATED;
        UUID id = transactions.execute(tx -> {
            UUID retrySource = lock(run, run.getStatus() == RunStatus.QUEUED ? "QUEUED" : "RUNNING");
            if (newAttempt) {
                db.update("""
                        INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at,current_line,
                            pre_attempt_sha,checkpoint_ref,pre_attempt_created_at,agent_session_id,retry_of_execution_id)
                        VALUES (?,?,?,?,?,'RUNNING',clock_timestamp(),?,?,?,?,?,?)
                        """, attempt.getId(), run.getId(), attempt.getNodeId(), attempt.getNodeKind(), attempt.getAttemptNo(),
                        attempt.getCurrentLine(), attempt.getPreAttemptSha(), attempt.getCheckpointRef(),
                        attempt.getPreAttemptCreatedAt() == null ? null : java.sql.Timestamp.from(attempt.getPreAttemptCreatedAt()), sessionId,
                        retrySource);
            } else {
                int changed = db.update("""
                        UPDATE node_executions SET agent_session_id=?, status='RUNNING', resource_version=resource_version+1
                        WHERE id=? AND run_id=? AND status IN ('RUNNING','WAITING_GATE') AND node_id=? AND agent_session_id=?
                        """, sessionId, attempt.getId(), run.getId(), run.getCurrentNodeId(), sessionId);
                if (changed != 1) throw new ConflictException("ACP attempt or saved session changed before prompt permission");
            }
            if (run.getStatus() == RunStatus.QUEUED) {
                db.update("""
                        UPDATE runs SET status='RUNNING', queued_reason=null, queued_at=null, debug_new_session_pending=false,
                            retry_source_execution_id=null, run_session_id=coalesce(run_session_id,?),
                            resource_version=resource_version+1 WHERE id=?
                        """, run.getAiSessionMode() == AiSessionMode.SHARED_RUN_SESSION ? sessionId : null, run.getId());
            }
            int turn = db.queryForObject("SELECT count(*) FROM run_effect WHERE node_execution_id=? AND effect_kind='ACP_PROMPT'",
                    Integer.class, attempt.getId()) + 1;
            registry.trace(run.getId(), "prompt_permitted", "worker_id=" + registry.workerId() + " assignment_version="
                    + run.getAssignmentVersion() + " attempt_id=" + attempt.getId() + " session_id=" + sessionId);
            return permitAttemptEffect(run, attempt.getId(), "ACP_PROMPT", "/" + turn,
                    Map.of("session_id", sessionId, "prompt_sha256", ChecksumUtil.sha256(prompt), "turn", turn));
        });
        run.setStatus(RunStatus.RUNNING);
        attempt.setStatus(NodeExecutionStatus.RUNNING);
        if (newAttempt) {
            audit.appendAudit(run.getId(), attempt.getId(), null, "node_execution_started", ActorType.SYSTEM, "runtime",
                    Map.of("node_id", attempt.getNodeId(), "node_kind", attempt.getNodeKind(), "attempt_no", attempt.getAttemptNo()));
        }
        try {
            controls.hit(WorkerTestControls.Point.BEFORE_PROMPT, run.getId());
            requireCurrent(run, "RUNNING");
        } catch (ConflictException unsent) {
            db.update("""
                    UPDATE run_effect SET state='CANCELLED', updated_at=clock_timestamp(), evidence=evidence || '{"sent":false}'::jsonb
                    WHERE id=? AND state='PERMITTED'
                    """, id);
            throw unsent;
        }
        return id;
    }

    public void confirmPrompt(RunEntity run, UUID effect, String stopReason) {
        controls.hit(WorkerTestControls.Point.AFTER_PROMPT, run.getId());
        confirm(run, effect, "RUNNING", Map.of("stop_reason", stopReason));
    }

    public void markPromptUnconfirmed(UUID effect, String code) {
        db.update("""
                UPDATE run_effect SET state='UNKNOWN', updated_at=clock_timestamp(), evidence=evidence || ?::jsonb
                WHERE id=? AND state='PERMITTED'
                """, encode(Map.of("error_code", code)), effect);
    }

    public UUID permitCommand(RunEntity run, NodeExecutionEntity attempt, boolean idempotent) {
        UUID id = transactions.execute(tx -> {
            lock(run, "RUNNING");
            return permitAttemptEffect(run, attempt.getId(), "COMMAND", "", Map.of("idempotent", idempotent));
        });
        requireCurrent(run, "RUNNING");
        return id;
    }

    public void confirmCommand(RunEntity run, UUID effect, int exitCode) {
        confirm(run, effect, "RUNNING", Map.of("exit_code", exitCode));
    }

    public UUID recoverySource(RunEntity run) {
        return db.queryForObject("""
                SELECT coalesce(?::uuid, (SELECT node_execution_id FROM audit_events
                    WHERE run_id=? AND event_type='run_crashed' ORDER BY sequence_no DESC LIMIT 1))
                """, UUID.class, run.getRetrySourceExecutionId(), run.getId());
    }

    public void validateRecovery(RunEntity run, UUID source, CrashRecoveryRequest request) {
        if (request != null) {
            if (request.expectedRunVersion() == null || !request.allowUncertainReplay()
                    || request.reason() == null || request.reason().isBlank() || request.reason().length() > 2000) {
                throw new ValidationException("Replay requires expected_run_version, allow_uncertain_replay and a reason of 1–2000 characters");
            }
            if (!Objects.equals(source, request.expectedExecutionId())
                    || request.expectedRunVersion() != run.getResourceVersion()) {
                throw new ConflictException("The crashed Run version or source attempt changed");
            }
        }
        if (source != null && request == null && Boolean.TRUE.equals(db.queryForObject(RETRY_LINE + """
                SELECT EXISTS(SELECT FROM run_effect e JOIN retry_line r ON r.id=e.node_execution_id
                    WHERE e.state IN ('PERMITTED','UNKNOWN','CONFIRMED') AND e.effect_kind IN ('ACP_PROMPT','COMMAND'))
                """, Boolean.class, source, run.getId()))) {
            throw new ConflictException("A previous effect may have been delivered. Confirm the crashed attempt, current Run version and reason to replay");
        }
    }

    public void verifyRecoveryInputs(RunEntity run) {
        var inputs = db.queryForList("""
                SELECT DISTINCT a.path, b.sha256 FROM run_input_blob b JOIN run_gate_request q ON q.id=b.request_id
                JOIN gate_instances g ON q.gate_id=g.id JOIN artifact_versions a ON a.node_execution_id=g.node_execution_id
                JOIN node_executions n ON n.id=a.node_execution_id
                WHERE n.current_line AND q.state='APPLIED' AND b.run_id=?
                  AND a.kind='HUMAN_INPUT' AND a.artifact_key=b.artifact_key AND a.checksum=b.sha256
                """, run.getId());
        try {
            var root = java.nio.file.Path.of(run.getWorkspaceRoot()).toRealPath();
            for (var input : inputs) {
                var path = java.nio.file.Path.of((String) input.get("path")).toRealPath();
                if (!path.startsWith(root) || !ChecksumUtil.sha256(java.nio.file.Files.readAllBytes(path)).equals(input.get("sha256"))) {
                    throw new ConflictException("Recovery input differs from the accepted Gate artifact");
                }
            }
        } catch (java.io.IOException missing) {
            throw new ConflictException("Recovery input or workspace is unavailable");
        }
    }

    private UUID permitAttemptEffect(RunEntity run, UUID attempt, String kind, String step, Map<String, ?> evidence) {
        UUID root = db.queryForObject(RETRY_LINE + "SELECT id FROM retry_line WHERE retry_of_execution_id IS NULL",
                UUID.class, attempt, run.getId());
        String key = root + step;
        var prior = db.query("""
                SELECT id,node_execution_id,state,last_delivery_decision_id FROM run_effect
                WHERE run_id=? AND effect_kind=? AND effect_key=? FOR UPDATE
                """, (rs, row) -> new PriorDelivery(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getObject(4, UUID.class)), run.getId(), kind, key).stream().findFirst().orElse(null);
        if (prior == null) return insert(run, attempt, kind, key, evidence);
        var decisions = db.queryForList("""
                SELECT a.payload_json FROM audit_events a JOIN node_executions n ON n.retry_of_execution_id=a.node_execution_id
                WHERE n.id=? AND a.run_id=? AND a.event_type='run_crash_recovery_requested'
                ORDER BY a.sequence_no DESC LIMIT 1
                """, String.class, attempt, run.getId());
        JsonNode decision = decisions.isEmpty() ? json.nullNode() : parse(decisions.getFirst());
        UUID decisionId = decision.hasNonNull("decision_id") ? UUID.fromString(decision.get("decision_id").asText()) : null;
        if (attempt.equals(prior.attempt()) || decisionId == null || decisionId.equals(prior.decisionId())
                || !("CANCELLED".equals(prior.state()) || decision.path("allow_uncertain_replay").asBoolean())) {
            throw new ConflictException("Effect replay needs a new recovery decision for this attempt");
        }
        db.update("""
                UPDATE run_effect SET node_execution_id=?, assignment_version=?, state='PERMITTED', evidence=?::jsonb,
                    last_delivery_decision_id=?, updated_at=clock_timestamp() WHERE id=?
                """, attempt, run.getAssignmentVersion(), encode(evidence), decisionId, prior.id());
        registry.trace(run.getId(), "effect_replay_permitted", "effect_id=" + prior.id() + " effect_key=" + key
                + " attempt_id=" + attempt + " decision_id=" + decisionId);
        return prior.id();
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
                return insert(run, null, "GIT_PUSH", repository.alias(),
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
        confirm(run, effect, "WAITING_PUBLISH", Map.of("observed_sha", remote));
    }

    private UUID insert(RunEntity run, UUID attempt, String kind, String key, Map<String, ?> evidence) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO run_effect(id,run_id,node_execution_id,assignment_version,effect_kind,effect_key,state,evidence)
                VALUES (?,?,?,?,?,?,'PERMITTED',?::jsonb)
                """, id, run.getId(), attempt, run.getAssignmentVersion(), kind, key, encode(evidence));
        return id;
    }

    private void confirm(RunEntity run, UUID id, String status, Map<String, ?> evidence) {
        transactions.executeWithoutResult(tx -> {
            lock(run, status);
            db.update("""
                    UPDATE run_effect SET state='CONFIRMED',evidence=evidence || ?::jsonb,updated_at=clock_timestamp()
                    WHERE id=? AND run_id=? AND assignment_version=?
                    """, encode(evidence), id, run.getId(), run.getAssignmentVersion());
        });
    }

    private UUID lock(RunEntity run, String status) { return verify(run, status, " FOR UPDATE"); }
    private void requireCurrent(RunEntity run, String status) { verify(run, status, ""); }

    private UUID verify(RunEntity run, String status, String lock) {
        var matches = db.queryForList("""
                SELECT retry_source_execution_id FROM runs WHERE id=? AND worker_id=? AND assignment_version=? AND status=? AND current_node_id=?
                """ + lock, UUID.class, run.getId(), registry.workerId(), run.getAssignmentVersion(), status, run.getCurrentNodeId());
        if (matches.isEmpty()) throw new ConflictException("Effect blocked by Run status, worker_id or assignment_version");
        return matches.getFirst();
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
    private record PriorDelivery(UUID id, UUID attempt, String state, UUID decisionId) {}
}
