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
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.AiClarificationForm;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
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
    private final ExecutionNodeExecutionRepository executions;
    private final ExecutionGateInstanceRepository gates;
    private final AuthorizationService authorization;
    private final BenchGatePolicyService benchmark;
    private final GateDecisionPolicyService gatePolicy;
    private final RunStateTxService runState;
    private final AiClarificationPaths paths;
    private final ClockPort clock;
    private final ObjectMapper mapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<GateInstanceEntity> open(UUID runId, UUID executionId, int turnNo, String assignee,
                                             JsonNode form, JsonNode summary) {
        RunEntity run = lockRun(runId);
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
        runState.saveClarificationRunState(run, gate, "gate_opened", ActorType.SYSTEM, "runtime",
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
        runState.saveClarificationRunState(run, gate, AuditEvent.GATE_INPUT_SUBMITTED, ActorType.HUMAN,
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
        GateInstanceEntity gate = getGate(gateId);
        NodeExecutionEntity execution = executionFor(gate);
        if (gate.getGateKind() != GateKind.AI_CLARIFICATION || gate.getStatus() != GateStatus.SUBMITTED
                || !runId.equals(gate.getRunId()) || !matchesExecution(run, execution, NodeExecutionStatus.WAITING_GATE)
                || !paths.workspaceAvailable(run, execution)) {
            return Optional.empty();
        }
        String reply = AiClarificationForm.reply(payload(gate).get("filled_form"));
        execution.setStatus(NodeExecutionStatus.RUNNING);
        executions.save(execution);
        run.setStatus(RunStatus.RUNNING);
        run.setQueuedGateId(null);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        runState.saveClarificationRunState(run, gate, AuditEvent.RUN_RESUMED, ActorType.SYSTEM, "runtime",
                Map.of("queued_reason", QUEUE_REASON, "turn_no", gate.getClarificationTurn()));
        return Optional.of(new Continuation(execution.getId(), gate.getClarificationTurn(), reply));
    }

    private boolean canAnswer(RunEntity run, GateInstanceEntity gate, User user) {
        NodeExecutionEntity execution = executionFor(gate);
        if (!isCurrentQuestion(run, gate) || !matchesExecution(run, execution, NodeExecutionStatus.WAITING_GATE)
                || !paths.workspaceAvailable(run, execution) || !benchmark.isClarificationAllowed(run, gate.getId(), user)) {
            return false;
        }
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), gate.getNodeId());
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

    private RunEntity lockRun(UUID runId) {
        return runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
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
