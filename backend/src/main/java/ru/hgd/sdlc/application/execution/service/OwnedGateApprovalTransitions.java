package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.BlockedCommand;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateFinalizationIntent;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

@Service
@RequiredArgsConstructor
public class OwnedGateApprovalTransitions {
    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository attempts;
    private final GateDecisionPolicyService gatePolicy;
    private final OwnedGateInputRepository pendingGates;
    private final OwnedGateInputTransitions guards;
    private final RunStateTxService state;
    private final ObjectMapper objectMapper;
    private final JsonPayloads json;

    @Transactional(readOnly = true)
    public Optional<PendingDecision> read(RunWork work, UUID gateId) {
        if (!guards.isCurrent(work, gateId)) {
            return Optional.empty();
        }
        var gate = gates.findById(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        return Optional.of(loadPending(work, gate));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean armRework(RunWork work, PendingDecision expected, OwnedGateReworkCommand command) {
        var locked = lockPending(work, expected);
        if (locked.isEmpty()) return false;
        var current = locked.get();
        if (!current.payload().has(GateFinalizationIntent.PAYLOAD_KEY)) {
            current.payload().set(GateFinalizationIntent.PAYLOAD_KEY, objectMapper.valueToTree(Map.of(
                    "kind", "worker_rework", "command_id", command.commandId(), "checkpoint", command.checkpoint())));
            current.gate().setPayloadJson(json.toJson(current.payload()));
            gates.save(current.gate());
        }
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishApproval(RunWork work, PendingDecision expected,
            RunStateTxService.GateApprovalTransitionCommand transition, GateDecisionExecution actor) {
        return finishApplied(work, expected, transition.expectedGateVersion(), current ->
                state.completeAcceptedGateApproval(current.run(), current.gate(), current.attempt(), transition, actor,
                        json.toJson(current.payload())));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishRework(RunWork work, PendingDecision expected,
            RunStateTxService.GateReworkTransitionCommand transition, GateDecisionExecution actor) {
        return finishApplied(work, expected, transition.expectedGateVersion(), current ->
                state.completeAcceptedGateRework(current.run(), current.gate(), current.attempt(), transition, actor,
                        json.toJson(current.payload())));
    }

    private boolean finishApplied(RunWork work, PendingDecision expected, long gateVersion,
            Consumer<PendingDecision> commit) {
        var locked = lockPending(work, expected).filter(row -> row.gate().getResourceVersion() == gateVersion);
        if (locked.isEmpty()) return false;
        var current = locked.get();
        if (!pendingGates.clearPendingGate(work.runId(), current.gate().getId())) {
            throw new ConflictException("The pending Gate changed during application");
        }
        current.entry().put("status", "APPLIED");
        current.entry().put("finished_at", Instant.now().toString());
        commit.accept(current);
        return true;
    }

    private Optional<PendingDecision> lockPending(RunWork work, PendingDecision expected) {
        UUID gateId = expected.gate().getId();
        if (!queue.lockForTransition(work, RunStatus.QUEUED)
                || pendingGates.pendingGateId(work.runId()).filter(gateId::equals).isEmpty()) {
            return Optional.empty();
        }
        var gate = gates.findByIdForUpdate(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        if (!pendingGates.lockAttempt(work.runId(), work.attemptId())) {
            return Optional.empty();
        }
        var current = loadPending(work, gate);
        return current.entry().equals(expected.entry()) ? Optional.of(current) : Optional.empty();
    }

    private PendingDecision loadPending(RunWork work, GateInstanceEntity gate) {
        var run = runs.findById(work.runId()).orElseThrow(() -> new ConflictException("The pending Run is missing"));
        if (run.getResourceVersion() != work.resourceVersion() || run.getStatus() != RunStatus.QUEUED
                || run.getClearedAt() != null || !run.getId().equals(gate.getRunId())
                || !work.nodeId().equals(gate.getNodeId()) || !Objects.equals(work.attemptId(), gate.getNodeExecutionId())
                || gate.getGateKind() != GateKind.HUMAN_APPROVAL || !HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
            throw new ConflictException("The pending approval no longer matches the Run");
        }
        var attempt = attempts.findByIdAndRunId(work.attemptId(), run.getId())
                .filter(row -> row.getStatus() == NodeExecutionStatus.WAITING_GATE
                        && NodeKind.HUMAN_APPROVAL.equals(row.getNodeKind()) && work.nodeId().equals(row.getNodeId()))
                .orElseThrow(() -> new ConflictException("The pending approval attempt no longer matches the Run"));

        JsonNode snapshot = json.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(snapshot instanceof ObjectNode payload) || !payload.path("worker_commands").isArray()) {
            throw new BlockedCommand(null, "INVALID_GATE_COMMAND");
        }
        var entries = new ArrayList<ObjectNode>();
        for (var entry : payload.path("worker_commands")) {
            if (entry instanceof ObjectNode command && "ACCEPTED".equals(command.path("status").asText())) {
                entries.add(command);
            }
        }
        if (entries.size() != 1) {
            throw new BlockedCommand(null, "INVALID_GATE_COMMAND");
        }
        var entry = entries.getFirst();
        String id = entry.path("command_id").asText(null);
        var schemaVersion = entry.path("schema_version");
        if (!schemaVersion.isIntegralNumber() || !schemaVersion.canConvertToInt() || schemaVersion.intValue() != 1) {
            throw new BlockedCommand(id, "UNSUPPORTED_SCHEMA_VERSION");
        }
        String route = switch (entry.path("kind").asText()) {
            case "APPROVE" -> TransitionName.ON_APPROVE;
            case "REWORK" -> TransitionName.ON_REWORK;
            default -> throw new BlockedCommand(id, "UNSUPPORTED_COMMAND_KIND");
        };
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), work.nodeId());
        var intent = payload.get(GateFinalizationIntent.PAYLOAD_KEY);
        int gateUpdates = 1;
        if (intent != null) {
            if (!TransitionName.ON_REWORK.equals(route) || !"worker_rework".equals(intent.path("kind").asText())
                    || !entry.path("command_id").equals(intent.path("command_id"))
                    || !entry.path("checkpoint").equals(intent.path("checkpoint"))) {
                throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
            }
            gateUpdates = 2;
        }
        if (id == null || !entry.hasNonNull("accepted_at") || !entry.hasNonNull("actor_id")
                || !entry.hasNonNull("actor_username") || !entry.hasNonNull("request")
                || !run.getId().toString().equals(entry.path("run_id").asText())
                || !gate.getId().toString().equals(entry.path("gate_id").asText())
                || !attempt.getId().toString().equals(entry.path("attempt_id").asText())
                || !sameVersion(entry, "expected_run_version", run.getResourceVersion() - 1)
                || !sameVersion(entry, "expected_gate_version", gate.getResourceVersion() - gateUpdates)
                || !sameVersion(entry, "expected_attempt_version", attempt.getResourceVersion())
                || !entry.hasNonNull("target_node_id")
                || !entry.path("target_node_id").asText().equals(node.getHandlerTransition(route))) {
            throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
        }
        return new PendingDecision(run, gate, attempt, node, payload, entry, route);
    }

    private boolean sameVersion(JsonNode entry, String key, long version) {
        var value = entry.path(key);
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() == version;
    }

    public record PendingDecision(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity attempt, NodeModel node,
                                  ObjectNode payload, ObjectNode entry, String route) {}
}
