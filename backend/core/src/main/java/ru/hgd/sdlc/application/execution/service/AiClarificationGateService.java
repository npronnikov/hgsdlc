package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.AiClarificationForm;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AiClarificationGateService implements ExecutionClarificationUseCase {
    public static final String QUEUE_REASON = "ai_clarification";
    private static final List<GateStatus> AWAITING_INPUT = List.of(GateStatus.AWAITING_INPUT);

    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final ExecutionNodeExecutionRepository executions;
    private final ExecutionGateInstanceRepository gates;
    private final AuthorizationService authorization;
    private final BenchGatePolicyService benchmark;
    private final AuditTxService audits;
    private final AfterCommitHookDispatcher hooks;
    private final ClockPort clock;
    private final ObjectMapper mapper;
    private final RunWorkerQueueRepository workerQueue;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<GateInstanceEntity> open(UUID runId, UUID executionId, int turnNo, String assignee,
                                             JsonNode form, JsonNode summary) {
        RunEntity run = lockRun(runId);
        return openQuestion(run, executionId, turnNo, assignee, form, summary);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<GateInstanceEntity> openOwned(RunWork work, int turnNo, JsonNode summary) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return Optional.empty();
        }
        RunEntity run = getRun(work.runId());
        var attempt = executions.findByIdAndRunId(work.attemptId(), work.runId()).orElse(null);
        if (!matchesExecution(run, attempt, NodeExecutionStatus.RUNNING)) {
            return Optional.empty();
        }

        if (summary == null || turnNo < 1 || !"needs_input".equals(summary.path("status").textValue())
                || !work.nodeId().equals(summary.path("step_id").textValue())
                || !summary.path("attempt").isIntegralNumber() || !summary.path("attempt").canConvertToInt()
                || summary.path("attempt").intValue() != attempt.getAttemptNo()) {
            throw new ValidationException("Clarification summary does not match the running attempt");
        }
        var node = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(mapper, run), work.nodeId());
        if (!AiClarificationPolicy.isAvailable(run, node)) {
            throw new ConflictException("Clarification is disabled for this attempt");
        }
        JsonNode form = summary.path("clarification").path("form");
        AiClarificationForm.validate(form);
        TeamRole assignee = AiClarificationPolicy.assignee(node);
        return openQuestion(run, attempt.getId(), turnNo, assignee == null ? null : assignee.name(), form, summary)
                .filter(gate -> gate.getStatus() == GateStatus.AWAITING_INPUT);
    }

    private Optional<GateInstanceEntity> openQuestion(RunEntity run, UUID executionId, int turnNo, String assignee,
            JsonNode form, JsonNode summary) {
        UUID runId = run.getId();
        var existing = gates.findByNodeExecutionIdAndClarificationTurn(executionId, turnNo);
        if (existing.isPresent()) {
            return existing;
        }
        NodeExecutionEntity execution = executions.findByIdAndRunId(executionId, runId).orElse(null);
        if (run.getStatus() != RunStatus.RUNNING || run.getClearedAt() != null
                || !matchesExecution(run, execution, NodeExecutionStatus.RUNNING)) {
            return Optional.empty();
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.set("original_form", form);
        payload.set("summary", summary);
        GateInstanceEntity gate = gates.save(GateInstanceEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(execution.getNodeId())
                .nodeExecutionId(executionId)
                .gateKind(GateKind.AI_CLARIFICATION)
                .clarificationTurn(turnNo)
                .status(GateStatus.AWAITING_INPUT)
                .assigneeRole(assignee)
                .payloadJson(payload.toString())
                .openedAt(clock.now())
                .build());
        execution.setStatus(NodeExecutionStatus.WAITING_GATE);
        executions.save(execution);
        run.setStatus(RunStatus.WAITING_GATE);
        saveGateRunState(run, gate, "gate_opened", ActorType.SYSTEM, "runtime",
                Map.of("gate_kind", "ai_clarification", "turn_no", turnNo));
        return Optional.of(gate);
    }

    @Override
    @Transactional(readOnly = true)
    public Clarification read(UUID gateId, User user) {
        GateInstanceEntity gate = getGate(gateId);
        RunEntity run = authorization.requireRunView(gate.getRunId(), user);
        requireClarification(gate);
        ObjectNode payload = payload(gate);
        return new Clarification(gate, payload.get("original_form"), payload.get("filled_form"),
                payload.get("summary"), payload.path("answered_by").asText(null), canAnswer(run, gate, user),
                run.getClearedAt() != null, gateId.equals(run.getQueuedGateId()));
    }

    public boolean isInboxTask(GateInstanceEntity gate, User user) {
        try {
            return canAnswer(authorization.requireRunView(gate.getRunId(), user), gate, user);
        } catch (NotFoundException | ForbiddenException ex) {
            return false;
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Decision answer(UUID gateId, long expectedVersion, UUID requestId, JsonNode answers, User user) {
        UUID runId = gates.findRunIdByGateId(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        RunEntity run = lockRun(runId);
        authorization.requireRunView(runId, user);
        GateInstanceEntity gate = getGate(gateId);
        requireClarification(gate);
        ObjectNode payload = payload(gate);
        if (payload.has("request_id")) {
            if (requestId.toString().equals(payload.path("request_id").asText())
                    && user.getId().toString().equals(payload.path("answered_by_id").asText())
                    && expectedVersion == payload.path("expected_version").asLong()
                    && answers.equals(payload.get("answers"))) {
                return new Decision(gateId, UUID.fromString(payload.path("decision_id").asText()), run.getStatus());
            }
            throw new ConflictException("Clarification already has an answer");
        }
        if (run.getClearedAt() != null) {
            throw new ConflictException("Run workspace was cleared");
        }
        if (gate.getResourceVersion() != expectedVersion || !isCurrentQuestion(run, gate)) {
            throw new ConflictException("Clarification is no longer accepting this version");
        }
        if (!canAnswer(run, gate, user)) {
            throw new ForbiddenException("Actor cannot answer this clarification");
        }

        JsonNode filledForm = AiClarificationForm.answer(payload.get("original_form"), answers);
        Instant now = clock.now();
        UUID decisionId = UUID.randomUUID();
        payload.set("answers", answers);
        payload.set("filled_form", filledForm);
        payload.put("request_id", requestId.toString());
        payload.put("expected_version", expectedVersion);
        payload.put("decision_id", decisionId.toString());
        payload.put("answered_by_id", user.getId().toString());
        payload.put("answered_by", user.getUsername());
        gate.setPayloadJson(payload.toString());
        gate.setClosedAt(now);
        gate.setStatus(GateStatus.SUBMITTED);
        gates.save(gate);
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedGateId(gateId);
        run.setQueuedAt(now);
        run.setQueuedReason(QUEUE_REASON);
        saveGateRunState(run, gate, AuditEvent.GATE_INPUT_SUBMITTED, ActorType.HUMAN,
                user.getId().toString(), Map.of("gate_kind", "ai_clarification",
                        "decision_id", decisionId, "queued_reason", QUEUE_REASON));
        return new Decision(gateId, decisionId, run.getStatus());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Continuation> claim(UUID runId, UUID gateId, long epoch) {
        RunEntity run = lockRun(runId);
        if (run.getStatus() != RunStatus.QUEUED || !gateId.equals(run.getQueuedGateId())
                || run.getDebugContinuationEpoch() != epoch || run.getClearedAt() != null) {
            return Optional.empty();
        }
        return claimAnswer(run, getGate(gateId), null);
    }

    @Transactional(readOnly = true)
    public Optional<OwnedReply> readOwnedReply(RunWork work, UUID gateId) {
        var owner = new Identity(work.workerId(), work.incarnationId());
        if (workerQueue.findOwnedRun(owner, work.runId())
                .filter(row -> row.status() == RunStatus.QUEUED && row.fence().equals(work)).isEmpty()) {
            return Optional.empty();
        }
        RunEntity run = getRun(work.runId());
        if (!gateId.equals(run.getQueuedGateId()) || run.getClearedAt() != null) {
            return Optional.empty();
        }
        return gates.findById(gateId).flatMap(gate -> readAnswer(run, gate)).map(ClaimableAnswer::ownedReply);
    }

    /** The owner must have prepared a load of this attempt's saved ACP session before claiming it. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Continuation> claimOwned(RunWork work, UUID gateId, OwnedReply expected, String preparedSessionId) {
        if (work.attemptId() == null || !expected.sessionId().equals(preparedSessionId)
                || !workerQueue.lockForTransition(work, RunStatus.QUEUED)) {
            return Optional.empty();
        }
        RunEntity run = getRun(work.runId());
        if (!gateId.equals(run.getQueuedGateId()) || run.getClearedAt() != null) {
            return Optional.empty();
        }
        return gates.findByIdForUpdate(gateId).flatMap(gate -> claimAnswer(run, gate, expected));
    }

    private Optional<ClaimableAnswer> readAnswer(RunEntity run, GateInstanceEntity gate) {
        if (gate.getGateKind() != GateKind.AI_CLARIFICATION || gate.getStatus() != GateStatus.SUBMITTED
                || !run.getId().equals(gate.getRunId())) {
            return Optional.empty();
        }
        NodeExecutionEntity execution = executionFor(gate);
        if (!matchesExecution(run, execution, NodeExecutionStatus.WAITING_GATE)) {
            return Optional.empty();
        }
        String reply = AiClarificationForm.reply(payload(gate).get("filled_form"));
        return Optional.of(new ClaimableAnswer(execution,
                new Continuation(execution.getId(), gate.getClarificationTurn(), reply)));
    }

    private Optional<Continuation> claimAnswer(RunEntity run, GateInstanceEntity gate, OwnedReply expected) {
        var current = readAnswer(run, gate)
                .filter(answer -> expected == null || expected.equals(answer.ownedReply()));
        if (current.isEmpty()) {
            return Optional.empty();
        }
        var answer = current.get();
        answer.execution().setStatus(NodeExecutionStatus.RUNNING);
        executions.save(answer.execution());
        run.setStatus(RunStatus.RUNNING);
        run.setQueuedGateId(null);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        saveGateRunState(run, gate, AuditEvent.RUN_RESUMED, ActorType.SYSTEM, "runtime",
                Map.of("queued_reason", QUEUE_REASON, "turn_no", gate.getClarificationTurn()));
        return Optional.of(answer.continuation());
    }

    private record ClaimableAnswer(NodeExecutionEntity execution, Continuation continuation) {
        OwnedReply ownedReply() {
            return new OwnedReply(continuation, execution.getAgentSessionId());
        }
    }

    public record OwnedReply(Continuation answer, String sessionId) {}

    private void saveGateRunState(RunEntity run, GateInstanceEntity gate, String event,
            ActorType actorType, String actor, Map<String, Object> details) {
        runs.save(run);
        RunScheduleStatus.updateLastRunStatus(schedules, run, clock);
        audits.appendAuditInCurrentTransaction(run.getId(), gate.getNodeExecutionId(), gate.getId(),
                event, actorType, actor, details, clock.now());
        WebhookEvent.fromAuditEvent(event).ifPresent(webhook -> hooks.dispatch(run.getId(), webhook));
    }

    private boolean canAnswer(RunEntity run, GateInstanceEntity gate, User user) {
        NodeExecutionEntity execution = executionFor(gate);
        if (!isCurrentQuestion(run, gate) || !matchesExecution(run, execution, NodeExecutionStatus.WAITING_GATE)
                || !benchmark.isClarificationAllowed(run, gate.getId(), user)) {
            return false;
        }
        var node = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(mapper, run), gate.getNodeId());
        TeamRole assignee = AiClarificationPolicy.assignee(node);
        return AiClarificationPolicy.isAvailable(run, node) && (authorization.isPlatformOperator(user)
                || (assignee == null ? RoleAssignments.TEAM_MEMBER_ROLES.stream().anyMatch(user::hasTeamRole)
                                     : user.hasTeamRole(assignee)));
    }

    private boolean isCurrentQuestion(RunEntity run, GateInstanceEntity gate) {
        return run.getStatus() == RunStatus.WAITING_GATE && run.getClearedAt() == null
                && gate.getStatus() == GateStatus.AWAITING_INPUT && gate.getClosedAt() == null
                && gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(run.getId(), AWAITING_INPUT)
                        .filter(active -> active.getId().equals(gate.getId())).isPresent();
    }

    private boolean matchesExecution(RunEntity run, NodeExecutionEntity execution, NodeExecutionStatus status) {
        return execution != null && run.getId().equals(execution.getRunId())
                && Objects.equals(run.getCurrentNodeId(), execution.getNodeId())
                && NodeKind.AI.equals(execution.getNodeKind()) && execution.getStatus() == status
                && execution.getAgentSessionId() != null
                && executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), execution.getNodeId())
                        .filter(latest -> latest.getId().equals(execution.getId())).isPresent();
    }

    private NodeExecutionEntity executionFor(GateInstanceEntity gate) {
        return executions.findByIdAndRunId(gate.getNodeExecutionId(), gate.getRunId()).orElse(null);
    }

    private RunEntity getRun(UUID runId) {
        return runs.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private RunEntity lockRun(UUID runId) {
        return RunStatusChangeLock.lock(runs, schedules, runId);
    }

    private GateInstanceEntity getGate(UUID gateId) {
        return gates.findById(gateId).orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }

    private static void requireClarification(GateInstanceEntity gate) {
        if (gate.getGateKind() != GateKind.AI_CLARIFICATION) {
            throw new ValidationException("Gate is not ai_clarification");
        }
    }

    private ObjectNode payload(GateInstanceEntity gate) {
        try {
            return (ObjectNode) mapper.readTree(gate.getPayloadJson());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored clarification is invalid", ex);
        }
    }

    public record Continuation(UUID executionId, int answeredTurnNo, String reply) {}
}
