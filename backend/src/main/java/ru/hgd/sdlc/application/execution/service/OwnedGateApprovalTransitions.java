package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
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
import ru.hgd.sdlc.application.execution.command.OwnedGateApprovalCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputTransitions.BlockedCommand;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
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
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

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
    public Optional<PendingApproval> read(RunWork work, UUID gateId) {
        if (!guards.isCurrent(work, gateId)) {
            return Optional.empty();
        }
        var gate = gates.findById(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        return Optional.of(loadPending(work, gate));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishApplied(RunWork work, OwnedGateApprovalCommand expected,
            RunStateTxService.GateApprovalTransitionCommand transition, GateDecisionExecution actor) {
        if (!queue.lockForTransition(work, RunStatus.QUEUED)
                || pendingGates.pendingGateId(work.runId()).filter(expected.gateId()::equals).isEmpty()) {
            return false;
        }
        var gate = gates.findByIdForUpdate(expected.gateId())
                .orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        if (!pendingGates.lockAttempt(work.runId(), work.attemptId())) {
            return false;
        }
        var current = loadPending(work, gate);
        if (!current.command().equals(expected) || !expected.targetNodeId().equals(transition.transitionTargetNodeId())) {
            return false;
        }

        if (!pendingGates.clearPendingGate(work.runId(), gate.getId())) {
            throw new ConflictException("The pending Gate changed during approval");
        }
        current.entry().put("status", "APPLIED");
        current.entry().put("finished_at", Instant.now().toString());
        state.completeAcceptedGateApproval(current.run(), gate, current.attempt(), transition, actor,
                json.toJson(current.payload()));
        return true;
    }

    private PendingApproval loadPending(RunWork work, GateInstanceEntity gate) {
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
        if (!"APPROVE".equals(entry.path("kind").asText())) {
            throw new BlockedCommand(id, "UNSUPPORTED_COMMAND_KIND");
        }
        OwnedGateApprovalCommand command;
        try {
            command = objectMapper.treeToValue(entry, OwnedGateApprovalCommand.class);
        } catch (JsonProcessingException malformed) {
            throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
        }
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), work.nodeId());
        if (command.commandId() == null || command.acceptedAt() == null || command.request() == null
                || command.actorId() == null || command.actorUsername() == null || command.approvalIdentity() == null
                || !run.getId().equals(command.runId()) || !gate.getId().equals(command.gateId())
                || !attempt.getId().equals(command.attemptId())
                || command.expectedRunVersion() + 1 != run.getResourceVersion()
                || command.expectedGateVersion() + 1 != gate.getResourceVersion()
                || command.expectedAttemptVersion() != attempt.getResourceVersion()
                || command.targetNodeId() == null || !command.targetNodeId().equals(node.getHandlerTransition(TransitionName.ON_APPROVE))
                || !payload.path("review_base_head_shas").equals(command.reviewBaseHeadShas())) {
            throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
        }
        return new PendingApproval(run, gate, attempt, node, payload, entry, command);
    }

    public record PendingApproval(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity attempt, NodeModel node,
                                  ObjectNode payload, ObjectNode entry, OwnedGateApprovalCommand command) {}
}
