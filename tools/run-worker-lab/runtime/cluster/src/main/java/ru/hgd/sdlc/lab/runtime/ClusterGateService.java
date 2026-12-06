package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateActionResponse;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateApproveRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateReworkRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateSubmitInputRequest;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapper;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ClusterGateService {
    private static final ThreadLocal<Pending> LOCAL_GATE = new ThreadLocal<>();
    private static final ThreadLocal<AcceptedReworkSnapshot> LOCAL_REWORK = new ThreadLocal<>();
    private static final ThreadLocal<AcceptedReviewOutcome> LOCAL_REVIEW = new ThreadLocal<>();

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final WorkerRegistryService registry;
    private final ObjectProvider<RunWorkerApplicationService> workers;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository attempts;
    private final UserRepository users;
    private final AuthorizationService authorization;
    private final GateDecisionPolicyService policy;
    private final GateReviewPolicyService review;
    private final ObjectProvider<GateDecisionService> engine;
    private final AcpProcessLifecyclePort acp;
    private final RuntimeRestMapper mapper;
    private final ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository reviewComments;
    private final ru.hgd.sdlc.application.execution.service.GateReworkInstructionService instructions;
    private final WorkerTestControls controls;

    public enum Action {
        INPUT("on_submit"), APPROVE("on_approve"), REWORK("on_rework"), ANSWER("continue_attempt"),
        REVIEW_OUTCOME("apply_review_outcome");
        private final String transition;
        Action(String transition) { this.transition = transition; }
    }

    public record Answer(@JsonProperty("expected_gate_version") Long expectedVersion, String text) {}

    private record Pending(UUID id, UUID gateId, UUID actorId, UUID key, Action action, long expectedVersion, long discussionVersion,
                           String hash, String body) {
        GateActionResponse receipt() {
            return new GateActionResponse(gateId, "accepted", expectedVersion, "queued", action.transition, null);
        }
    }

    public static boolean canApply(RunEntity run, UUID gateId) {
        Pending pending = LOCAL_GATE.get();
        return run.getStatus() == RunStatus.QUEUED && pending != null && pending.gateId().equals(gateId)
                && pending.gateId().equals(run.getPendingGateId());
    }

    public static AcceptedReworkSnapshot acceptedRework(UUID gateId) {
        Pending pending = LOCAL_GATE.get();
        if (pending == null || (pending.action() != Action.REWORK && pending.action() != Action.REVIEW_OUTCOME)
                || !pending.gateId().equals(gateId)) return null;
        return LOCAL_REWORK.get();
    }

    public static AcceptedReviewOutcome acceptedReview(UUID gateId) {
        Pending pending = LOCAL_GATE.get();
        return pending != null && pending.action() == Action.REVIEW_OUTCOME && pending.gateId().equals(gateId)
                ? LOCAL_REVIEW.get() : null;
    }

    public static boolean applyingInput() {
        Pending pending = LOCAL_GATE.get();
        return pending != null && pending.action() == Action.INPUT;
    }

    /** A committed acceptance is a ready receipt even while its owner work is still pending. */
    public GateActionResponse completed(UUID gateId, UUID key, Action action, Object request, User actor) {
        var saved = pending("WHERE gate_id=? AND request_key=? AND actor_id=? AND action=?", gateId, key, actor.getId(), action.name());
        if (saved == null) return null;
        if (!saved.hash().equals(ChecksumUtil.sha256(encode(request)))) throw new ConflictException("Idempotency key reused with different request");
        return saved.receipt();
    }

    public GateActionResponse accept(UUID gateId, UUID key, Action action, Long expected, Object request, User actor) {
        if (expected == null || key == null) throw new ValidationException("Idempotency-Key and expected_gate_version are required");
        UUID runId = gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found")).getRunId();
        String encoded = encode(request);
        String hash = ChecksumUtil.sha256(encoded);
        Pending accepted;
        try {
            accepted = transactions.execute(tx -> {
                RunEntity run = runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found"));
                var gate = gates.findByIdForUpdate(gateId).orElseThrow(() -> new NotFoundException("Gate not found"));
                if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) review.requireAssignee(gate, actor);
                else authorization.requireGateRespond(gateId, actor);
                var replay = pending("WHERE gate_id=? AND request_key=? AND actor_id=? AND action=?", gateId, key,
                        actor.getId(), action.name());
                if (replay != null) {
                    if (!replay.hash().equals(hash)) throw new ConflictException("Idempotency key reused with different request");
                    registry.trace(runId, "gate_request_replayed", action + " gate_id=" + gateId + " request=" + replay.id());
                    return replay;
                }
                if (run.getStatus() != RunStatus.WAITING_GATE || run.getPendingGateId() != null
                        || !Objects.equals(run.getCurrentNodeId(), gate.getNodeId()) || gate.getResourceVersion() != expected
                        || gate.getClosedAt() != null) {
                    throw new ConflictException("Gate version or current Run state changed");
                }
                NodeExecutionEntity attempt = attempts.findById(gate.getNodeExecutionId()).orElseThrow();
                if (attempt.getStatus() != NodeExecutionStatus.WAITING_GATE) throw new ConflictException("Attempt is not waiting at Gate");
                long discussions = gate.getGateKind() == GateKind.HUMAN_APPROVAL ? discussionVersion(gateId) : 0L;
                if (action == Action.REWORK && gate.getGateKind() == GateKind.HUMAN_APPROVAL
                        && ((GateReworkRequest) request).expectedDiscussionVersion() == null) {
                    throw new ValidationException("expected_discussion_version is required for approval rework");
                }
                if (action == Action.REWORK && ((GateReworkRequest) request).expectedDiscussionVersion() != null
                        && ((GateReworkRequest) request).expectedDiscussionVersion() != discussions) {
                    throw new ConflictException("expected_discussion_version mismatch");
                }
                List<SubmittedArtifact> inputs = validate(action, request, run, gate, actor);
                UUID receiptId = UUID.randomUUID();
                Object persisted = switch (action) {
                    case INPUT -> ((GateSubmitInputRequest) request).comment();
                    case REWORK -> freezeRework(run, gate, (GateReworkRequest) request, actor, discussions);
                    default -> request;
                };
                db.update("""
                        INSERT INTO run_gate_request(id,run_id,gate_id,request_key,actor_id,ingress_worker,action,
                            expected_gate_version,discussion_version,request_hash,request_json,state)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,'ACCEPTED')
                        """, receiptId, runId, gateId, key, actor.getId(), registry.workerId(), action.name(), expected,
                        discussions, hash, encode(persisted));
                for (SubmittedArtifact input : inputs) {
                    byte[] content = decode(input);
                    String expectedSha = inputSnapshot(gate.getPayloadJson(), input).path("sha256").asText();
                    db.update("""
                            INSERT INTO run_input_blob(run_id,request_id,artifact_key,path,scope,content,sha256,expected_previous_sha)
                            VALUES (?,?,?,?,?,?,?,?)
                            """, runId, receiptId, input.artifactKey(), input.path(), input.scope(), content,
                            ChecksumUtil.sha256(content), expectedSha);
                }
                if (action == Action.ANSWER) {
                    JsonNode question = decodeJson(gate.getPayloadJson(), JsonNode.class);
                    db.update("""
                            UPDATE gate_instances SET status='SUBMITTED', closed_at=clock_timestamp(),
                                payload_json=?, resource_version=resource_version+1 WHERE id=?
                            """, encode(Map.of("question_key", question.path("question_key").asText(),
                            "question", question.path("question").asText(), "answer", ((Answer) request).text(),
                            "answered_by", actor.getUsername())), gateId);
                    db.update("UPDATE run_gate_request SET state='APPLIED', applied_at=clock_timestamp() WHERE id=?", receiptId);
                }
                db.update("""
                        UPDATE runs SET status='QUEUED', pending_gate_id=?, queued_reason='gate_decision',
                            queued_at=clock_timestamp(), resource_version=resource_version+1 WHERE id=?
                        """, gateId, runId);
                registry.trace(runId, "gate_request_accepted", action + " gate_id=" + gateId + " expected_gate_version="
                        + expected + " discussion_version=" + discussions + " current_attempt=" + gate.getNodeExecutionId());
                return new Pending(receiptId, gateId, actor.getId(), key, action, expected, discussions, hash, encode(persisted));
            });
        } catch (ConflictException failure) {
            registry.trace(runId, "gate_request_conflict", action + " gate_id=" + gateId
                    + " expected_gate_version=" + expected + " reason=" + failure.getMessage());
            throw failure;
        }
        workers.getObject().wake(runId);
        return accepted.receipt();
    }

    private List<SubmittedArtifact> validate(Action action, Object request, RunEntity run,
                                             ru.hgd.sdlc.domain.execution.GateInstanceEntity gate, User actor) {
        return switch (action) {
            case INPUT -> {
                var command = mapper.toSubmitInputCommand((GateSubmitInputRequest) request);
                policy.validateSubmitInputCommand(command);
                policy.validateSubmitInputGateState(gate, command.expectedGateVersion());
                var node = policy.requireNode(policy.parseFlowSnapshot(run), gate.getNodeId());
                review.requireInputAction(gate, run, node, actor);
                var accepted = new java.util.HashSet<String>();
                for (SubmittedArtifact artifact : command.artifacts()) {
                    JsonNode frozen = inputSnapshot(gate.getPayloadJson(), artifact);
                    if (!accepted.add(frozen.path("workspace_path").asText())) throw new ValidationException("Duplicate input path");
                    byte[] bytes = decode(artifact);
                    if (bytes.length == 0 || bytes.length > 5_242_880 || new String(bytes, StandardCharsets.UTF_8).isBlank()) {
                        throw new ValidationException("Artifact must contain between 1 byte and 5 MiB of nonblank data");
                    }
                    if (ChecksumUtil.sha256(bytes).equals(frozen.path("sha256").asText()) && frozen.path("required").asBoolean()) {
                        throw new ValidationException("Required input has the same contents: " + artifact.path());
                    }
                }
                for (JsonNode artifact : decodeJson(gate.getPayloadJson(), JsonNode.class).path("human_input_artifacts")) {
                    if (artifact.path("required").asBoolean() && !accepted.contains(artifact.path("workspace_path").asText())) {
                        throw new ValidationException("Missing required input: " + artifact.path("path").asText());
                    }
                }
                yield command.artifacts();
            }
            case APPROVE -> {
                var command = mapper.toApproveGateCommand((GateApproveRequest) request);
                policy.validateApproveCommand(command);
                policy.validateApproveGateState(gate, command.expectedGateVersion());
                review.requireAssigneeAction(gate, run, actor);
                yield List.of();
            }
            case REWORK -> {
                var command = mapper.toReworkGateCommand((GateReworkRequest) request);
                policy.validateReworkCommand(command);
                policy.validateReworkGateState(gate, command.expectedGateVersion());
                var flow = policy.parseFlowSnapshot(run);
                var node = policy.requireNode(flow, gate.getNodeId());
                policy.resolveReworkPlan(run, flow, node.getHandlerTransition("on_rework"), command);
                if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) review.requireAssigneeAction(gate, run, actor);
                else review.requireInputAction(gate, run, node, actor);
                yield List.of();
            }
            case ANSWER -> {
                if (gate.getGateKind() != GateKind.AI_CLARIFICATION || gate.getStatus() != GateStatus.AWAITING_INPUT) {
                    throw new ConflictException("Clarification is closed");
                }
                String text = ((Answer) request).text();
                if (text == null || text.isBlank() || text.length() > 16000) throw new ValidationException("Invalid clarification answer");
                yield List.of();
            }
            case REVIEW_OUTCOME -> throw new ValidationException("Review outcomes are accepted by the vote transaction");
        };
    }

    void apply(RunEntity run) {
        Pending accepted = pending("WHERE gate_id=? AND state='ACCEPTED'", run.getPendingGateId());
        if (accepted == null) return;
        var gate = gates.findById(accepted.gateId()).orElseThrow();
        try {
            if (gate.getClosedAt() == null) {
                User user = accepted.action() == Action.REVIEW_OUTCOME ? null : users.findById(accepted.actorId())
                        .orElseThrow(() -> new ConflictException("Actor no longer exists"));
                LOCAL_GATE.set(accepted);
                AcceptedReworkSnapshot rework = null;
                if (accepted.action() == Action.REVIEW_OUTCOME) {
                    var outcome = decodeJson(accepted.body(), AcceptedReviewOutcome.class);
                    if (outcome.assignmentVersion() != run.getAssignmentVersion()
                            || !outcome.gateAttemptId().equals(gate.getNodeExecutionId())) {
                        throw new ConflictException("Accepted review assignment or source attempt changed");
                    }
                    LOCAL_REVIEW.set(outcome);
                    rework = outcome.rework();
                } else if (accepted.action() == Action.REWORK) {
                    rework = decodeJson(accepted.body(), AcceptedReworkSnapshot.class);
                }
                if (rework != null) {
                    var snapshot = rework;
                    if (snapshot.assignmentVersion() != run.getAssignmentVersion()
                            || !snapshot.gateAttemptId().equals(gate.getNodeExecutionId())) {
                        throw new ConflictException("Accepted rework assignment or source attempt changed");
                    }
                    if (!snapshot.sourceAttempts().equals(sourceAttempts(run.getId()))
                            || !snapshot.checkpointEvidence().equals(checkpointEvidence(run.getId()))) {
                        throw new ConflictException("Accepted rework source session or checkpoint changed");
                    }
                    LOCAL_REWORK.set(snapshot);
                }
                controls.hit(WorkerTestControls.Point.BEFORE_GATE_APPLY, run.getId());
                switch (accepted.action()) {
                    case INPUT -> engine.getObject().submitInput(gate.getId(), mapper.toSubmitInputCommand(input(accepted)), user);
                    case APPROVE -> engine.getObject().approveGate(gate.getId(), mapper.toApproveGateCommand(
                            decodeJson(accepted.body(), GateApproveRequest.class)), accepted.key(), user);
                    case REWORK -> {
                        var command = LOCAL_REWORK.get().command();
                        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) engine.getObject().requestRework(gate.getId(), command, accepted.key(), user);
                        else engine.getObject().requestRework(gate.getId(), command, user);
                    }
                    case ANSWER -> throw new IllegalStateException("The answer already closed the clarification gate");
                    case REVIEW_OUTCOME -> engine.getObject().applyReviewOutcome(gate.getId(), LOCAL_REVIEW.get().cycleId());
                }
            }
            finish(run, accepted, "APPLIED", "Prior Gate decision committed on the owner");
        } catch (ConflictException | ForbiddenException | ValidationException | UnprocessableEntityException failure) {
            if (Thread.currentThread().isInterrupted()) throw failure;
            finish(run, accepted, "CONFLICT", failure.getMessage());
        } finally {
            LOCAL_REWORK.remove();
            LOCAL_GATE.remove();
            LOCAL_REVIEW.remove();
        }
    }

    private AcceptedReworkSnapshot freezeRework(RunEntity run, ru.hgd.sdlc.domain.execution.GateInstanceEntity gate,
            GateReworkRequest request, User actor, long discussionVersion) {
        var comments = reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId());
        var requested = mapper.toReworkGateCommand(request);
        var attribution = new ru.hgd.sdlc.application.execution.support.GateDecisionExecution(
                ActorType.HUMAN, actor.getUsername(), null, null, actor.getId(), actor.getUsername());
        return freezeRework(run, gate, requested, attribution, comments, discussionVersion);
    }

    public AcceptedReworkSnapshot freezeReviewRework(RunEntity run, ru.hgd.sdlc.domain.execution.GateInstanceEntity gate,
            ru.hgd.sdlc.application.execution.command.ReworkGateCommand requested,
            ru.hgd.sdlc.application.execution.support.GateDecisionExecution attribution) {
        return freezeRework(run, gate, requested, attribution,
                reviewComments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()), discussionVersion(gate.getId()));
    }

    private AcceptedReworkSnapshot freezeRework(RunEntity run, ru.hgd.sdlc.domain.execution.GateInstanceEntity gate,
            ru.hgd.sdlc.application.execution.command.ReworkGateCommand requested,
            ru.hgd.sdlc.application.execution.support.GateDecisionExecution attribution,
            List<ru.hgd.sdlc.domain.execution.GateReviewCommentEntity> comments, long discussionVersion) {
        var command = policy.keepChangesForFileComments(requested, comments);
        var flow = policy.parseFlowSnapshot(run);
        String target = policy.requireNode(flow, gate.getNodeId()).getHandlerTransition("on_rework");
        var plan = policy.resolveReworkPlan(run, flow, target, command);
        command = new ru.hgd.sdlc.application.execution.command.ReworkGateCommand(command.expectedGateVersion(),
                command.comment(), command.instruction(), plan.keepChanges(), plan.sessionPolicyEffective().apiValue(),
                command.reviewedArtifactVersionIds(), command.reviewCommentsIncluded());
        String instruction = instructions.build(gate, command, attribution, comments);
        var discussion = json.valueToTree(Map.of(
                "roots", db.queryForList("SELECT * FROM gate_review_comments WHERE gate_id=? ORDER BY created_at,id", gate.getId()),
                "replies", db.queryForList("SELECT * FROM gate_review_replies WHERE gate_id=? ORDER BY created_at,id", gate.getId())));
        return new AcceptedReworkSnapshot(requested, command, instruction, target,
                comments.stream().map(ru.hgd.sdlc.domain.execution.GateReviewCommentEntity::getId).toList(),
                discussion, sourceAttempts(run.getId()), checkpointEvidence(run.getId()),
                gate.getNodeExecutionId(), run.getAssignmentVersion(), discussionVersion);
    }

    private JsonNode sourceAttempts(UUID runId) {
        return json.valueToTree(db.queryForList("""
                SELECT id,node_id,checkpoint_ref,agent_session_id FROM node_executions WHERE run_id=? ORDER BY started_at,id
                """, runId));
    }

    private JsonNode checkpointEvidence(UUID runId) {
        return json.valueToTree(db.queryForList("""
                SELECT node_execution_id,payload_json FROM audit_events WHERE run_id=? AND event_type='checkpoint_created'
                ORDER BY sequence_no
                """, runId));
    }

    private GateSubmitInputRequest input(Pending pending) {
        var input = db.query("SELECT artifact_key,path,scope,content,sha256 FROM run_input_blob WHERE request_id=? ORDER BY path",
                (rs, row) -> {
                    byte[] bytes = rs.getBytes(4);
                    if (!ChecksumUtil.sha256(bytes).equals(rs.getString(5))) throw new ConflictException("Input blob checksum changed");
                    return new ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.SubmittedArtifactRequest(
                            rs.getString(1), rs.getString(2), rs.getString(3), Base64.getEncoder().encodeToString(bytes));
                }, pending.id());
        return new GateSubmitInputRequest(pending.expectedVersion(), input, decodeJson(pending.body(), String.class));
    }

    public String requireInputPrecondition(RunEntity run, SubmittedArtifact input, String actualSha) {
        Pending applying = LOCAL_GATE.get();
        if (applying == null || applying.action() != Action.INPUT) throw new IllegalStateException("No accepted input is active");
        var matches = db.query("""
                SELECT b.sha256, b.expected_previous_sha FROM run_input_blob b JOIN runs r ON r.id=b.run_id
                WHERE b.request_id=? AND b.artifact_key=? AND b.path=? AND b.scope=?
                  AND r.status='QUEUED' AND r.pending_gate_id=? AND r.worker_id=? AND r.assignment_version=?
                """, (rs, row) -> List.of(rs.getString(1), rs.getString(2)), applying.id(), input.artifactKey(), input.path(),
                input.scope(), applying.gateId(), registry.workerId(), run.getAssignmentVersion());
        if (matches.isEmpty()) throw new ConflictException("Input write rejected by Run status or owner assignment");
        var hashes = matches.getFirst();
        if (!hashes.getFirst().equals(actualSha) && !hashes.getLast().equals(actualSha == null ? "" : actualSha)) {
            throw new ConflictException("Workspace input no longer matches the Gate snapshot");
        }
        return hashes.getFirst();
    }

    public boolean hasRecordedInput(NodeExecutionEntity execution, String sha, String absolutePath) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM artifact_versions WHERE node_execution_id=? AND kind='HUMAN_INPUT' AND checksum=? AND path=?)
                """, Boolean.class, execution.getId(), sha, absolutePath));
    }

    private JsonNode inputSnapshot(String payload, SubmittedArtifact input) {
        for (JsonNode candidate : decodeJson(payload, JsonNode.class).path("human_input_artifacts")) {
            if (candidate.path("artifact_key").asText().equals(input.artifactKey()) && candidate.path("path").asText().equals(input.path())
                    && candidate.path("scope").asText().equals(input.scope())) return candidate;
        }
        throw new ValidationException("Artifact is outside the saved input contract: " + input.path());
    }

    private void finish(RunEntity run, Pending pending, String result, String reason) {
        transactions.executeWithoutResult(tx -> {
            var fresh = runs.findByIdForUpdate(run.getId()).orElseThrow();
            if (!registry.workerId().equals(fresh.getWorkerId()) || fresh.getAssignmentVersion() != run.getAssignmentVersion()
                    || fresh.getStatus() == RunStatus.STOPPING || fresh.getStatus() == RunStatus.CANCELLED) return;
            db.update("UPDATE run_gate_request SET state=?,applied_at=clock_timestamp() WHERE id=? AND state='ACCEPTED'",
                    result, pending.id());
            db.update("""
                    UPDATE runs SET pending_gate_id=null, status=CASE WHEN ?='CONFLICT' AND current_node_id=?
                        THEN 'WAITING_GATE' ELSE status END, resource_version=resource_version+1
                    WHERE id=? AND pending_gate_id=?
                    """, result, run.getCurrentNodeId(), run.getId(), pending.gateId());
            registry.trace(run.getId(), "gate_request_" + result.toLowerCase(java.util.Locale.ROOT), reason);
        });
    }

    public boolean openQuestion(RunEntity run, NodeExecutionEntity attempt, String response) {
        JsonNode question = parseQuestion(response);
        if (question == null) return false;
        UUID gateId = UUID.randomUUID();
        boolean opened = Boolean.TRUE.equals(transactions.execute(tx -> {
            var current = runs.findByIdForUpdate(run.getId()).orElseThrow();
            if (current.getStatus() != RunStatus.RUNNING || !registry.workerId().equals(current.getWorkerId())
                    || current.getAssignmentVersion() != run.getAssignmentVersion()
                    || !current.getCurrentNodeId().equals(attempt.getNodeId())) return false;
            db.update("""
                    UPDATE node_executions SET status='WAITING_GATE', resource_version=resource_version+1
                    WHERE id=? AND status='RUNNING' AND agent_session_id IS NOT NULL
                    """, attempt.getId());
            db.update("""
                    INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,payload_json,opened_at)
                    VALUES (?,?,?,?,'AI_CLARIFICATION','AWAITING_INPUT',?,clock_timestamp())
                    """, gateId, run.getId(), attempt.getId(), attempt.getNodeId(), encode(Map.of(
                    "question_key", question.path("questionKey").asText(), "question", question.path("questionText").asText())));
            db.update("UPDATE runs SET status='WAITING_GATE',pending_gate_id=null,resource_version=resource_version+1 WHERE id=?",
                    run.getId());
            registry.trace(run.getId(), "clarification_opened", "attempt_id=" + attempt.getId() + " gate_id=" + gateId);
            return true;
        }));
        if (opened) acp.suspendIdle(run.getId());
        return opened;
    }

    public NodeExecutionEntity resumedAttempt(RunEntity run) {
        if (run.getPendingGateId() == null) return null;
        var gate = gates.findById(run.getPendingGateId()).orElseThrow();
        if (gate.getGateKind() != GateKind.AI_CLARIFICATION || gate.getStatus() != GateStatus.SUBMITTED
                || !gate.getNodeId().equals(run.getCurrentNodeId())) return null;
        return attempts.findById(gate.getNodeExecutionId()).orElseThrow();
    }

    public String clarificationAnswer(RunEntity run, NodeExecutionEntity attempt) {
        if (run.getPendingGateId() == null) return null;
        return gates.findById(run.getPendingGateId()).filter(gate -> gate.getGateKind() == GateKind.AI_CLARIFICATION
                && gate.getNodeExecutionId().equals(attempt.getId()) && gate.getStatus() == GateStatus.SUBMITTED)
                .map(gate -> decodeJson(gate.getPayloadJson(), JsonNode.class).path("answer").asText()).orElse(null);
    }

    private JsonNode parseQuestion(String response) {
        if (response == null) return null;
        String value = response.strip();
        if (value.startsWith("```json") && value.endsWith("```")) value = value.substring(7, value.length() - 3).strip();
        if (!value.startsWith("{")) return null;
        try {
            JsonNode object = json.readTree(value);
            return "needs_clarification".equals(object.path("kind").asText())
                    && !object.path("questionText").asText().isBlank() && !object.path("questionKey").asText().isBlank()
                    ? object : null;
        } catch (JsonProcessingException malformed) {
            return null;
        }
    }

    private Pending pending(String predicate, Object... args) {
        return db.query("""
                SELECT id,gate_id,actor_id,request_key,action,expected_gate_version,discussion_version,request_hash,request_json
                FROM run_gate_request
                """ + predicate, (rs, row) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), Action.valueOf(rs.getString(5)), rs.getLong(6),
                rs.getLong(7), rs.getString(8), rs.getString(9)), args).stream().findFirst().orElse(null);
    }

    public long discussionVersion(UUID gateId) {
        return db.queryForObject("""
                SELECT (SELECT count(*) FROM gate_review_comments WHERE gate_id=?)
                     + (SELECT count(*) FROM gate_review_replies WHERE gate_id=?)
                """, Long.class, gateId, gateId);
    }

    private byte[] decode(SubmittedArtifact input) {
        try {
            return Base64.getDecoder().decode(input.contentBase64());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid content_base64");
        }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new ValidationException("Invalid request payload"); }
    }

    private <T> T decodeJson(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Invalid saved Gate payload", failure); }
    }
}
